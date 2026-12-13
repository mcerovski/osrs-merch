package com.osrsmerch.ui;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.osrsmerch.data.model.Timeseries.TimeseriesPoint;
import java.util.List;
import org.junit.Test;

public class ItemDetailPanelTest
{
	@Test
	public void rangeIgnoresGapsAndSharesScale()
	{
		double[] r = ItemDetailPanel.Sparkline.range(
			List.of(new double[]{10, Double.NaN, 30}, new double[]{5, 20}), false);
		assertArrayEquals(new double[]{5, 30}, r, 0);
	}

	@Test
	public void rangeNullWhenNoData()
	{
		assertNull(ItemDetailPanel.Sparkline.range(List.of(new double[]{Double.NaN}), false));
		assertNull(ItemDetailPanel.Sparkline.range(List.of(), true));
	}

	@Test
	public void barsStartAtZero()
	{
		double[] r = ItemDetailPanel.Sparkline.range(List.of(new double[]{4, 8}), true);
		assertArrayEquals(new double[]{0, 8}, r, 0);
	}

	@Test
	public void fractionScalesAndFlatIsMidHeight()
	{
		assertEquals(0.25, ItemDetailPanel.Sparkline.fraction(15, 10, 30), 1e-9);
		assertEquals(0.5, ItemDetailPanel.Sparkline.fraction(7, 7, 7), 1e-9);
	}

	@Test
	public void nullPricesBecomeGaps()
	{
		List<TimeseriesPoint> pts = List.of(new TimeseriesPoint(1, 100.0, 2, null, 3));
		assertEquals(100.0, ItemDetailPanel.prices(pts, true)[0], 0);
		assertTrue(Double.isNaN(ItemDetailPanel.prices(pts, false)[0]));
		assertEquals(5.0, ItemDetailPanel.volumes(pts)[0], 0);
	}
}
