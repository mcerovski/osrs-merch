package com.osrsmerch.data.model;

import java.util.Collections;
import java.util.Map;
import lombok.Value;

/** Per-item volume windows for one hourly bucket. */
@Value
public class HourlyVolumes
{
	/** Top-level {@code timestamp} from the API; hour-aligned. */
	long bucketStart;
	/** Item id to its window; unmodifiable. */
	Map<Integer, VolumeWindow> windows;

	public HourlyVolumes(long bucketStart, Map<Integer, VolumeWindow> windows)
	{
		this.bucketStart = bucketStart;
		this.windows = Collections.unmodifiableMap(windows);
	}
}
