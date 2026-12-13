package com.osrsmerch.data.model;

import java.time.Instant;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.Value;

/** Immutable view of everything the UI needs: metadata, latest prices, recent hourly volumes, and status. */
@Value
public class MarketSnapshot
{
	private static final int MAX_HOURS = 4;
	private static final long WINDOW_SECONDS = 3 * 3600L;

	public static final MarketSnapshot EMPTY =
		new MarketSnapshot(Map.of(), Map.of(), List.of(), null, null, false, false);

	Map<Integer, ItemMeta> items;
	/** Only ids present in {@link #items}. */
	Map<Integer, PricePoint> latest;
	/** Newest first, at most 4, all within 4 h of the newest. */
	List<HourlyVolumes> hours;
	/** Nullable. */
	Instant latestFetchedAt;
	/** Null after a success. */
	String lastError;
	/** True until the first successful live /latest this session. */
	boolean fromCache;
	/** True when fromCache, or the most recent /latest attempt failed. */
	boolean offline;

	private MarketSnapshot(Map<Integer, ItemMeta> items, Map<Integer, PricePoint> latest,
		List<HourlyVolumes> hours, Instant latestFetchedAt, String lastError, boolean fromCache, boolean offline)
	{
		this.items = items;
		this.latest = latest;
		this.hours = hours;
		this.latestFetchedAt = latestFetchedAt;
		this.lastError = lastError;
		this.fromCache = fromCache;
		this.offline = offline;
	}

	public static MarketSnapshot of(Map<Integer, ItemMeta> items, Map<Integer, PricePoint> latest,
		List<HourlyVolumes> hours, Instant latestFetchedAt, String lastError, boolean fromCache, boolean offline)
	{
		Map<Integer, ItemMeta> itemsCopy = Collections.unmodifiableMap(new HashMap<>(items));
		Map<Integer, PricePoint> latestCopy = new HashMap<>(latest);
		latestCopy.keySet().retainAll(itemsCopy.keySet());

		List<HourlyVolumes> sorted = hours.stream()
			.sorted(Comparator.comparingLong(HourlyVolumes::getBucketStart).reversed())
			.collect(Collectors.toList());
		List<HourlyVolumes> hoursCopy = sorted.isEmpty()
			? List.of()
			: sorted.stream()
				.filter(h -> h.getBucketStart() >= sorted.get(0).getBucketStart() - WINDOW_SECONDS)
				.limit(MAX_HOURS)
				.collect(Collectors.toUnmodifiableList());

		return new MarketSnapshot(itemsCopy, Collections.unmodifiableMap(latestCopy), hoursCopy,
			latestFetchedAt, lastError, fromCache, offline || fromCache);
	}

	/** Copy with {@code lastError} set; marks offline when the /latest attempt itself failed. */
	public MarketSnapshot withError(String error, boolean latestFailed)
	{
		return new MarketSnapshot(items, latest, hours, latestFetchedAt, error, fromCache,
			offline || latestFailed);
	}
}
