package com.osrsmerch.ui;

import static org.junit.Assert.assertEquals;

import com.osrsmerch.engine.RankingSettings.CapitalResolution;
import com.osrsmerch.engine.RankingSettings.CapitalSource;
import org.junit.Test;

public class MerchPanelCapitalTextTest
{
	@Test
	public void manualShowsFormattedValue()
	{
		assertEquals("1,000,000",
			MerchPanel.capitalText(new CapitalResolution(1_000_000L, CapitalSource.MANUAL, false)));
	}

	@Test
	public void detectedOrNoneIsEmpty()
	{
		assertEquals("", MerchPanel.capitalText(new CapitalResolution(5L, CapitalSource.DETECTED, true)));
		assertEquals("", MerchPanel.capitalText(new CapitalResolution(0L, CapitalSource.NONE, false)));
	}
}
