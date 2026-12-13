package com.osrsmerch.data;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.osrsmerch.data.model.HourlyVolumes;
import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.data.model.PricePoint;
import com.osrsmerch.data.model.Timeseries;
import com.osrsmerch.data.model.VolumeWindow;
import java.io.IOException;
import java.io.Reader;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Synchronous client for the OSRS wiki real-time prices API. Callers run it on the plugin executor. */
@Slf4j
public class WikiPriceClient
{
	public static final String DEFAULT_BASE_URL = "https://prices.runescape.wiki/api/v1/osrs";
	public static final String USER_AGENT = "osrs-merch RuneLite plugin (github.com/mcerovski/osrs-merch)";

	private static final long FIVE_MIN_WINDOW_SECONDS = 86400L;

	private final OkHttpClient http;
	private final Gson gson;
	private final HttpUrl baseUrl;
	private final AtomicBoolean warned403 = new AtomicBoolean();

	public WikiPriceClient(OkHttpClient http, Gson gson, HttpUrl baseUrl)
	{
		this.http = http;
		this.gson = gson;
		this.baseUrl = baseUrl;
	}

	/** Derives a client with short timeouts, sharing the injected pool and dispatcher. */
	public static OkHttpClient httpClient(OkHttpClient injected)
	{
		return injected.newBuilder()
			.connectTimeout(3, TimeUnit.SECONDS)
			.readTimeout(5, TimeUnit.SECONDS)
			.callTimeout(5, TimeUnit.SECONDS)
			.build();
	}

	public List<ItemMeta> mapping() throws IOException
	{
		return fetch(url("mapping"), this::parseMapping);
	}

	public Map<Integer, PricePoint> latest() throws IOException
	{
		return fetch(url("latest"), this::parseLatest);
	}

	/** @param timestamp hour-aligned bucket start, or null for the latest bucket */
	public HourlyVolumes hourly(Long timestamp) throws IOException
	{
		HttpUrl.Builder b = baseUrl.newBuilder().addPathSegment("1h");
		if (timestamp != null)
		{
			b.addQueryParameter("timestamp", Long.toString(timestamp));
		}
		return fetch(b.build(), this::parseHourly);
	}

	public Timeseries timeseries(int itemId, String timestep, Instant now) throws IOException
	{
		HttpUrl url = baseUrl.newBuilder().addPathSegment("timeseries")
			.addQueryParameter("id", Integer.toString(itemId))
			.addQueryParameter("timestep", timestep)
			.build();
		return fetch(url, r -> parseTimeseries(r, itemId, timestep, now));
	}

	// ---- parsing ----

	public List<ItemMeta> parseMapping(Reader reader) throws IOException
	{
		return parse(() ->
		{
			List<ItemMeta> out = new ArrayList<>();
			for (JsonElement e : gson.fromJson(reader, JsonElement.class).getAsJsonArray())
			{
				JsonObject o = e.getAsJsonObject();
				JsonElement limit = o.get("limit");
				JsonElement members = o.get("members");
				out.add(new ItemMeta(
					o.get("id").getAsInt(),
					o.get("name").getAsString(),
					isNull(limit) ? null : limit.getAsInt(),
					!isNull(members) && members.getAsBoolean()));
			}
			return out;
		});
	}

	public Map<Integer, PricePoint> parseLatest(Reader reader) throws IOException
	{
		return parse(() ->
		{
			Map<Integer, PricePoint> out = new HashMap<>();
			JsonObject data = gson.fromJson(reader, JsonObject.class).getAsJsonObject("data");
			for (Map.Entry<String, JsonElement> e : data.entrySet())
			{
				JsonObject o = e.getValue().getAsJsonObject();
				out.put(Integer.valueOf(e.getKey()),
					new PricePoint(longOrNull(o, "high"), longOrNull(o, "highTime"),
						longOrNull(o, "low"), longOrNull(o, "lowTime")));
			}
			return out;
		});
	}

	public HourlyVolumes parseHourly(Reader reader) throws IOException
	{
		return parse(() ->
		{
			JsonObject root = gson.fromJson(reader, JsonObject.class);
			Map<Integer, VolumeWindow> windows = new HashMap<>();
			for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("data").entrySet())
			{
				windows.put(Integer.valueOf(e.getKey()), window(e.getValue().getAsJsonObject()));
			}
			return new HourlyVolumes(root.get("timestamp").getAsLong(), windows);
		});
	}

	Timeseries parseTimeseries(Reader reader, int itemId, String timestep, Instant now) throws IOException
	{
		return parse(() ->
		{
			List<Timeseries.TimeseriesPoint> pts = new ArrayList<>();
			for (JsonElement e : gson.fromJson(reader, JsonObject.class).getAsJsonArray("data"))
			{
				JsonObject o = e.getAsJsonObject();
				VolumeWindow w = window(o);
				pts.add(new Timeseries.TimeseriesPoint(o.get("timestamp").getAsLong(),
					w.getAvgHighPrice(), w.getHighVolume(), w.getAvgLowPrice(), w.getLowVolume()));
			}
			pts.sort((a, b) -> Long.compare(a.getTimestamp(), b.getTimestamp()));
			if ("5m".equals(timestep) && !pts.isEmpty())
			{
				long cutoff = pts.get(pts.size() - 1).getTimestamp() - FIVE_MIN_WINDOW_SECONDS;
				pts.removeIf(p -> p.getTimestamp() < cutoff);
			}
			return new Timeseries(itemId, timestep, pts, now);
		});
	}

	// ---- helpers ----

	private interface Parser<T>
	{
		T parse(Reader reader) throws IOException;
	}

	private interface Body<T>
	{
		T get();
	}

	/** Runs a parse body, turning any malformed-payload runtime failure into an IOException. */
	private static <T> T parse(Body<T> body) throws IOException
	{
		try
		{
			return body.get();
		}
		catch (JsonParseException | IllegalStateException | ClassCastException
			| NullPointerException | NumberFormatException | UnsupportedOperationException e)
		{
			throw new IOException("Malformed price API response", e);
		}
	}

	private HttpUrl url(String segment)
	{
		return baseUrl.newBuilder().addPathSegment(segment).build();
	}

	private <T> T fetch(HttpUrl url, Parser<T> parser) throws IOException
	{
		Request req = new Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build();
		log.debug("GET {}", url.encodedPath());
		try (Response res = http.newCall(req).execute())
		{
			if (!res.isSuccessful())
			{
				if (res.code() == 403 && warned403.compareAndSet(false, true))
				{
					log.warn("User-Agent rejected");
				}
				throw new PriceApiException(res.code());
			}
			ResponseBody body = res.body();
			if (body == null)
			{
				throw new IOException("Empty response body");
			}
			return parser.parse(body.charStream());
		}
	}

	private static boolean isNull(JsonElement e)
	{
		return e == null || e.isJsonNull();
	}

	private static Long longOrNull(JsonObject o, String key)
	{
		JsonElement e = o.get(key);
		return isNull(e) ? null : e.getAsLong();
	}

	private static Double doubleOrNull(JsonObject o, String key)
	{
		JsonElement e = o.get(key);
		return isNull(e) ? null : e.getAsDouble();
	}

	private static long longOrZero(JsonObject o, String key)
	{
		Long v = longOrNull(o, key);
		return v == null ? 0L : v;
	}

	private static VolumeWindow window(JsonObject o)
	{
		return new VolumeWindow(doubleOrNull(o, "avgHighPrice"), longOrZero(o, "highPriceVolume"),
			doubleOrNull(o, "avgLowPrice"), longOrZero(o, "lowPriceVolume"));
	}
}
