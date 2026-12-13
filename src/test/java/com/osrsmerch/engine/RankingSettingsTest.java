package com.osrsmerch.engine;

import com.osrsmerch.engine.RankingSettings.CapitalResolution;
import com.osrsmerch.engine.RankingSettings.CapitalSource;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class RankingSettingsTest
{
	@Test
	public void coinValueAddsThousandPerPlatinumToken()
	{
		assertEquals(5_000L, RankingSettings.coinValue(2_000, 3));
		assertEquals(0L, RankingSettings.coinValue(0, 0));
		assertEquals(1_000L, RankingSettings.coinValue(0, 1));
	}

	@Test
	public void detectedSumsInventoryAndBank()
	{
		long inventory = RankingSettings.coinValue(2_000_000, 3);
		long bank = RankingSettings.coinValue(5_000_000, 0);
		CapitalResolution r = RankingSettings.resolveCapital(null, inventory, bank);
		assertEquals(7_003_000L, r.getCapital());
		assertEquals(CapitalSource.DETECTED, r.getSource());
		assertTrue(r.isBankKnown());
	}

	@Test
	public void manualWinsOverDetected()
	{
		CapitalResolution r = RankingSettings.resolveCapital(1_000_000L, 5_003_000L, 5_000_000L);
		assertEquals(1_000_000L, r.getCapital());
		assertEquals(CapitalSource.MANUAL, r.getSource());
	}

	@Test
	public void manualZeroStillWins()
	{
		CapitalResolution r = RankingSettings.resolveCapital(0L, 100L, 100L);
		assertEquals(0L, r.getCapital());
		assertEquals(CapitalSource.MANUAL, r.getSource());
	}

	@Test
	public void bankUnknownUsesInventoryOnly()
	{
		CapitalResolution r = RankingSettings.resolveCapital(null, 2_003_000L, null);
		assertEquals(2_003_000L, r.getCapital());
		assertEquals(CapitalSource.DETECTED, r.getSource());
		assertFalse(r.isBankKnown());
	}

	@Test
	public void inventoryUnknownUsesBankOnly()
	{
		CapitalResolution r = RankingSettings.resolveCapital(null, null, 5_000_000L);
		assertEquals(5_000_000L, r.getCapital());
		assertEquals(CapitalSource.DETECTED, r.getSource());
		assertTrue(r.isBankKnown());
	}

	@Test
	public void nothingKnownIsNone()
	{
		CapitalResolution r = RankingSettings.resolveCapital(null, null, null);
		assertEquals(0L, r.getCapital());
		assertEquals(CapitalSource.NONE, r.getSource());
		assertFalse(r.isBankKnown());
	}
}
