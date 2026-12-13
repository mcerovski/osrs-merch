package com.osrsmerch.data.model;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import lombok.Value;

/** Price/volume timeseries for one item. */
@Value
public class Timeseries
{
	int itemId;
	/** {@code 5m} or {@code 24h}. */
	String timestep;
	/** Ascending by timestamp; 5m trimmed to last 24 h; unmodifiable. */
	List<TimeseriesPoint> points;
	/** Cache valid for 5 min. */
	Instant fetchedAt;

	public Timeseries(int itemId, String timestep, List<TimeseriesPoint> points, Instant fetchedAt)
	{
		this.itemId = itemId;
		this.timestep = timestep;
		this.points = Collections.unmodifiableList(points);
		this.fetchedAt = fetchedAt;
	}

	@Value
	public static class TimeseriesPoint
	{
		long timestamp;
		Double avgHighPrice;
		long highVolume;
		Double avgLowPrice;
		long lowVolume;
	}
}
