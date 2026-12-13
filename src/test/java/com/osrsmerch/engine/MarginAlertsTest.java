package com.osrsmerch.engine;

import com.osrsmerch.data.model.ItemMeta;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Before;
import org.junit.Test;

public class MarginAlertsTest
{
	private static final int ID = 4151;
	private static final long T = 5_000L;

	private MarginAlerts alerts;

	@Before
	public void setUp()
	{
		alerts = new MarginAlerts();
	}

	private List<Integer> check(Long current)
	{
		Map<Integer, Long> cur = current == null ? Collections.emptyMap() : Map.of(ID, current);
		return alerts.check(Map.of(ID, T), cur);
	}

	@Test
	public void firstObservationBelowThresholdNoAlert()
	{
		assertTrue(check(4_800L).isEmpty());
	}

	@Test
	public void crossingThresholdAlertsExactlyOnce()
	{
		check(4_800L);
		assertEquals(List.of(ID), check(5_200L));
	}

	@Test
	public void stayingAtOrAboveThresholdDoesNotRealert()
	{
		check(4_800L);
		check(5_200L);
		assertTrue(check(5_300L).isEmpty());
		assertTrue(check(5_000L).isEmpty());
	}

	@Test
	public void droppingBelowThenRisingAgainAlertsOnce()
	{
		check(4_800L);
		assertEquals(List.of(ID), check(5_200L));
		assertTrue(check(4_900L).isEmpty());
		assertEquals(List.of(ID), check(5_100L));
	}

	@Test
	public void firstObservationAtOrAboveThresholdNoAlertAndNotArmed()
	{
		assertTrue(check(5_200L).isEmpty());
		assertTrue(check(5_300L).isEmpty());
	}

	@Test
	public void missingCurrentValueKeepsArmedState()
	{
		check(4_800L);
		assertTrue(check(null).isEmpty());
		assertEquals(List.of(ID), check(5_300L));
	}

	@Test
	public void removedThresholdForgetsState()
	{
		check(4_800L);
		assertTrue(alerts.check(Collections.emptyMap(), Map.of(ID, 5_200L)).isEmpty());
		// state forgotten: 5,300 is a first observation at/above threshold, so no alert
		assertTrue(check(5_300L).isEmpty());
	}

	@Test
	public void resetClearsAllState()
	{
		check(4_800L);
		alerts.reset();
		assertTrue(check(5_200L).isEmpty());
	}

	private static Opportunity opp(long profit, long ageSeconds)
	{
		return new Opportunity((ItemMeta) null, 0, 0, 0, profit, 0, 0, 0, null, 0, 0, ageSeconds, false, 0, 0);
	}

	@Test
	public void alertableProfitsExcludesMissingStaleAndOffline()
	{
		Map<Integer, Opportunity> evaluated = new java.util.HashMap<>();
		evaluated.put(1, opp(100, 60));
		evaluated.put(2, null);
		evaluated.put(3, opp(300, 3601));
		Duration max = Duration.ofHours(1);

		assertEquals(Map.of(1, 100L), MarginAlerts.alertableProfits(evaluated, false, max));
		assertTrue(MarginAlerts.alertableProfits(evaluated, true, max).isEmpty());
	}

	@Test
	public void messageHasNoPlayerData()
	{
		assertEquals("Abyssal whip margin 120 gp reached 100 gp", MarginAlerts.message("Abyssal whip", 120, 100));
	}
}
