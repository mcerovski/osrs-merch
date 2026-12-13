package com.osrsmerch;

import com.osrsmerch.data.model.HourlyVolumes;
import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.data.model.MarketSnapshot;
import com.osrsmerch.data.model.PricePoint;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class MarketSnapshotTest
{
	private static HourlyVolumes hour(long t)
	{
		return new HourlyVolumes(t, Map.of());
	}

	@Test
	public void dropsLatestIdsNotInItems()
	{
		PricePoint p = new PricePoint(1L, 1L, 1L, 1L);
		MarketSnapshot s = MarketSnapshot.of(Map.of(1, new ItemMeta(1, "a", null, false)),
			Map.of(1, p, 2, p), List.of(), null, null, false, false);
		assertEquals(Map.of(1, p), s.getLatest());
	}

	@Test
	public void hoursNewestFirstMaxFourWithinWindow()
	{
		long h = 3600;
		MarketSnapshot s = MarketSnapshot.of(Map.of(), Map.of(),
			List.of(hour(0), hour(10 * h), hour(9 * h), hour(8 * h), hour(7 * h), hour(6 * h), hour(5 * h)),
			null, null, false, false);
		assertEquals(List.of(10 * h, 9 * h, 8 * h, 7 * h),
			s.getHours().stream().map(HourlyVolumes::getBucketStart).collect(java.util.stream.Collectors.toList()));
	}

	@Test
	public void hoursOutsideFourHourWindowDropped()
	{
		long h = 3600;
		MarketSnapshot s = MarketSnapshot.of(Map.of(), Map.of(),
			List.of(hour(10 * h), hour(6 * h)), null, null, false, false);
		assertEquals(1, s.getHours().size());
	}

	@Test
	public void fromCacheForcesOffline()
	{
		assertTrue(MarketSnapshot.of(Map.of(), Map.of(), List.of(), null, null, true, false).isOffline());
	}

	@Test
	public void withErrorSetsOfflineOnlyWhenLatestFailed()
	{
		MarketSnapshot s = MarketSnapshot.of(Map.of(), Map.of(), List.of(), Instant.EPOCH, null, false, false);
		assertFalse(s.withError("x", false).isOffline());
		assertTrue(s.withError("x", true).isOffline());
		assertEquals("x", s.withError("x", false).getLastError());
	}

	@Test(expected = UnsupportedOperationException.class)
	public void collectionsUnmodifiable()
	{
		MarketSnapshot.EMPTY.getItems().put(1, null);
	}
}
