package com.osrsmerch.data;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.osrsmerch.data.model.HourlyVolumes;
import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.data.model.MarketSnapshot;
import com.osrsmerch.data.model.PricePoint;
import com.osrsmerch.data.model.Timeseries;
import com.osrsmerch.data.model.VolumeWindow;
import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;

/**
 * Owns the market data: schedules the wiki API endpoints (due times, backoff), merges results and publishes
 * immutable {@link MarketSnapshot}s. All methods are called from the plugin executor thread only.
 */
@Slf4j
public class PriceRepository
{
	private static final int MAPPING = 0;
	private static final int LATEST = 1;
	private static final int HOURLY = 2;
	private static final int BACKFILL = 3;

	private static final long[] INTERVAL_MS = {24L * 3600_000, 60_000, 300_000, 0};
	private static final long MAX_BACKOFF_MS = 600_000;
	private static final long BASE_BACKOFF_MS = 60_000;
	private static final long HOUR_SECONDS = 3600L;
	private static final int BACKFILL_HOURS = 3;

	private static final String MAPPING_FILE = "mapping.json";
	private static final String LATEST_FILE = "latest.json";
	private static final String HOURLY_FILE = "hourly.json";
	private static final Duration TIMESERIES_TTL = Duration.ofMinutes(5);
	private static final TypeToken<List<ItemMeta>> ITEM_LIST = new TypeToken<>() {};
	private static final TypeToken<Map<Integer, PricePoint>> LATEST_MAP = new TypeToken<>() {};
	private static final TypeToken<Map<Integer, VolumeWindow>> WINDOW_MAP = new TypeToken<>() {};

	private final WikiPriceClient client;
	private final Gson gson;
	private final File cacheDir;
	private final Clock clock;
	private final AtomicReference<MarketSnapshot> snapshot = new AtomicReference<>(MarketSnapshot.EMPTY);

	private final long[] nextDueAt = new long[4];
	private final int[] failures = new int[4];
	private final String[] errors = new String[4];

	private final Map<String, Timeseries> timeseriesCache = new HashMap<>();

	private Map<Integer, ItemMeta> items = Collections.emptyMap();
	private Map<Integer, PricePoint> latest = Collections.emptyMap();
	private Instant latestFetchedAt;
	/** Keyed by the bucket timestamp that was requested. */
	private final Map<Long, HourlyVolumes> hours = new HashMap<>();
	/** Requested bucket of the last successful /1h, or null before the first. */
	private Long hourlyBucket;
	private boolean fromCache;
	private boolean dirty;

	public PriceRepository(WikiPriceClient client, Gson gson, File cacheDir, Clock clock)
	{
		this.client = client;
		this.gson = gson;
		this.cacheDir = cacheDir;
		this.clock = clock;
	}

	public MarketSnapshot snapshot()
	{
		return snapshot.get();
	}

	/** Forces /latest and /1h due now, unless they are backing off. */
	public void refreshNow()
	{
		for (int ep : new int[] {LATEST, HOURLY})
		{
			if (failures[ep] == 0)
			{
				nextDueAt[ep] = 0;
			}
		}
	}

	/** Fetches whatever is due. Returns true when a new snapshot was published (at most one per call). */
	public boolean poll()
	{
		long now = clock.millis();
		dirty = false;

		boolean ok = true;
		if (now >= nextDueAt[MAPPING])
		{
			ok = attempt(MAPPING, now, () -> items = toMap(client.mapping()));
		}
		if (ok && now >= nextDueAt[LATEST])
		{
			ok = attempt(LATEST, now, () ->
			{
				latest = client.latest();
				latestFetchedAt = Instant.ofEpochMilli(now);
				fromCache = false;
			});
		}
		boolean hourlyRan = false;
		if (ok && now >= nextDueAt[HOURLY])
		{
			hourlyRan = true;
			ok = attempt(HOURLY, now, () -> fetchCurrentHour(now));
		}
		if (ok && !hourlyRan && hourlyBucket != null && now >= nextDueAt[BACKFILL] && !missingBuckets().isEmpty())
		{
			attempt(BACKFILL, now, this::fetchBackfill);
		}

		if (!dirty)
		{
			return false;
		}
		snapshot.set(buildSnapshot());
		return true;
	}

	/** Publishes whatever the disk cache holds as a {@code fromCache} snapshot; corrupt files are set aside. */
	public void loadCache()
	{
		JsonObject mapping = readCache(MAPPING_FILE);
		JsonObject latestJson = readCache(LATEST_FILE);
		JsonObject hourly = readCache(HOURLY_FILE);
		boolean any = false;

		if (mapping != null)
		{
			try
			{
				List<ItemMeta> list = gson.fromJson(mapping.get("items"), ITEM_LIST.getType());
				long fetchedAt = mapping.get("fetchedAt").getAsLong();
				items = toMap(list);
				nextDueAt[MAPPING] = fetchedAt * 1000 + INTERVAL_MS[MAPPING];
				any = true;
			}
			catch (RuntimeException e)
			{
				quarantine(MAPPING_FILE, e);
			}
		}
		if (latestJson != null)
		{
			try
			{
				Map<Integer, PricePoint> data = gson.fromJson(latestJson.get("data"), LATEST_MAP.getType());
				long fetchedAt = latestJson.get("fetchedAt").getAsLong();
				latest = data;
				latestFetchedAt = Instant.ofEpochSecond(fetchedAt);
				any = true;
			}
			catch (RuntimeException e)
			{
				quarantine(LATEST_FILE, e);
			}
		}
		if (hourly != null)
		{
			try
			{
				Map<Long, HourlyVolumes> loaded = new HashMap<>();
				for (JsonElement el : hourly.getAsJsonArray("buckets"))
				{
					JsonObject b = el.getAsJsonObject();
					long ts = b.get("timestamp").getAsLong();
					Map<Integer, VolumeWindow> w = gson.fromJson(b.get("data"), WINDOW_MAP.getType());
					loaded.put(ts, new HourlyVolumes(ts, w));
				}
				if (!loaded.isEmpty())
				{
					hours.putAll(loaded);
					hourlyBucket = Collections.max(loaded.keySet());
					any = true;
				}
			}
			catch (RuntimeException e)
			{
				quarantine(HOURLY_FILE, e);
			}
		}

		if (any)
		{
			fromCache = latestFetchedAt != null;
			snapshot.set(buildSnapshot());
		}
	}

	/** Cached per (item, timestep) for 5 minutes; failures propagate and are not cached. */
	public synchronized Timeseries timeseries(int itemId, String timestep) throws IOException
	{
		Instant now = clock.instant();
		String key = itemId + ":" + timestep;
		Timeseries cached = timeseriesCache.get(key);
		if (cached != null && now.isBefore(cached.getFetchedAt().plus(TIMESERIES_TTL)))
		{
			return cached;
		}
		Timeseries fresh = client.timeseries(itemId, timestep, now);
		timeseriesCache.values().removeIf(t -> !now.isBefore(t.getFetchedAt().plus(TIMESERIES_TTL)));
		timeseriesCache.put(key, fresh);
		return fresh;
	}

	// ---- disk cache ----

	private JsonObject readCache(String name)
	{
		File f = new File(cacheDir, name);
		if (!f.isFile())
		{
			return null;
		}
		try (Reader r = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8))
		{
			return gson.fromJson(r, JsonObject.class);
		}
		catch (IOException | RuntimeException e)
		{
			quarantine(name, e);
			return null;
		}
	}

	private void quarantine(String name, Exception cause)
	{
		File f = new File(cacheDir, name);
		File target = new File(cacheDir, name + ".corrupt-" + clock.instant().getEpochSecond());
		log.warn("Cache file {} is unreadable ({}), moving it aside", name, cause.getClass().getSimpleName());
		try
		{
			Files.move(f.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
		}
		catch (IOException e)
		{
			log.warn("Could not rename corrupt cache file {}", name, e);
		}
	}

	private void persist(int ep, long nowMs)
	{
		JsonObject root = new JsonObject();
		String name;
		switch (ep)
		{
			case MAPPING:
				name = MAPPING_FILE;
				root.addProperty("fetchedAt", nowMs / 1000);
				root.add("items", gson.toJsonTree(new ArrayList<>(items.values())));
				break;
			case LATEST:
				name = LATEST_FILE;
				root.addProperty("fetchedAt", nowMs / 1000);
				root.add("data", gson.toJsonTree(latest));
				break;
			default:
				name = HOURLY_FILE;
				JsonArray buckets = new JsonArray();
				for (Map.Entry<Long, HourlyVolumes> e : hours.entrySet())
				{
					JsonObject b = new JsonObject();
					b.addProperty("timestamp", e.getKey());
					b.add("data", gson.toJsonTree(e.getValue().getWindows()));
					buckets.add(b);
				}
				root.add("buckets", buckets);
				break;
		}
		File tmp = new File(cacheDir, name + ".tmp");
		try
		{
			Files.createDirectories(cacheDir.toPath());
			Files.write(tmp.toPath(), gson.toJson(root).getBytes(StandardCharsets.UTF_8));
			Files.move(tmp.toPath(), new File(cacheDir, name).toPath(),
				StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		}
		catch (IOException e)
		{
			log.warn("Could not write cache file {}", name, e);
			tmp.delete();
		}
	}

	// ---- steps ----

	private interface Fetch
	{
		void run() throws IOException;
	}

	/** Runs one endpoint; returns false when a network failure means the rest of the tick must be skipped. */
	private boolean attempt(int ep, long now, Fetch fetch)
	{
		try
		{
			fetch.run();
		}
		catch (IOException e)
		{
			fail(ep, now, e);
			return e instanceof PriceApiException;
		}
		persist(ep == BACKFILL ? HOURLY : ep, now);
		failures[ep] = 0;
		nextDueAt[ep] = now + INTERVAL_MS[ep];
		errors[ep] = null;
		dirty = true;
		return true;
	}

	private void fail(int ep, long now, IOException e)
	{
		failures[ep]++;
		long wait = Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS << Math.min(failures[ep] - 1, 10));
		if (ep == HOURLY)
		{
			// Retrying /1h faster than its normal cadence is pointless.
			wait = Math.max(wait, INTERVAL_MS[HOURLY]);
		}
		nextDueAt[ep] = now + wait;
		String error = e instanceof PriceApiException ? e.getMessage() : "Network error: " + e.getClass().getSimpleName();
		log.debug("Endpoint {} failed ({}), retry in {} s", ep, error, wait / 1000);
		if (!error.equals(errors[ep]))
		{
			dirty = true;
		}
		errors[ep] = error;
	}

	/** Always asks for an explicit bucket (bare /1h can be stale); falls back one hour if it is still empty. */
	private void fetchCurrentHour(long nowMs) throws IOException
	{
		long bucket = Math.floorDiv(nowMs / 1000, HOUR_SECONDS) * HOUR_SECONDS - HOUR_SECONDS;
		HourlyVolumes h = client.hourly(bucket);
		if (h.getWindows().isEmpty())
		{
			bucket -= HOUR_SECONDS;
			h = client.hourly(bucket);
		}
		hourlyBucket = bucket;
		putHour(bucket, h);
	}

	private void fetchBackfill() throws IOException
	{
		for (long bucket : missingBuckets())
		{
			putHour(bucket, client.hourly(bucket));
		}
	}

	private List<Long> missingBuckets()
	{
		List<Long> missing = new ArrayList<>();
		for (int k = 1; k <= BACKFILL_HOURS; k++)
		{
			long bucket = hourlyBucket - k * HOUR_SECONDS;
			if (!hours.containsKey(bucket))
			{
				missing.add(bucket);
			}
		}
		return missing;
	}

	private void putHour(long bucket, HourlyVolumes h)
	{
		hours.put(bucket, h);
		long newest = Collections.max(hours.keySet());
		hours.keySet().removeIf(b -> b < newest - BACKFILL_HOURS * HOUR_SECONDS);
		dirty = true;
	}

	private MarketSnapshot buildSnapshot()
	{
		String lastError = null;
		for (String e : errors)
		{
			if (e != null)
			{
				lastError = e;
				break;
			}
		}
		return MarketSnapshot.of(items, latest, new ArrayList<>(hours.values()), latestFetchedAt,
			lastError, fromCache, errors[LATEST] != null);
	}

	private static Map<Integer, ItemMeta> toMap(List<ItemMeta> list)
	{
		Map<Integer, ItemMeta> out = new HashMap<>();
		for (ItemMeta m : list)
		{
			out.put(m.getId(), m);
		}
		return out;
	}
}
