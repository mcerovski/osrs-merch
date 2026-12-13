package com.osrsmerch.engine;

import java.util.Arrays;
import java.util.Collection;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
import org.junit.experimental.runners.Enclosed;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

@RunWith(Enclosed.class)
public class GeTaxTest
{
	private static final int NON_EXEMPT = 2;
	private static final int[] EXEMPT_IDS = {
		13190,
		3008, 3010, 3012, 3014,
		882, 884, 886,
		806, 807, 808,
		558,
		365, 2309, 1891, 2140, 2142, 347, 379, 355, 2327, 351, 329, 315, 361,
		8011, 8010, 8009, 28790, 8008, 8007, 8013,
		28824,
		3853, 2552,
		1755, 5325, 1785, 2347, 1733, 233, 5341, 8794, 5329, 5343, 1735, 952, 5331
	};

	@RunWith(Parameterized.class)
	public static class TaxRows
	{
		@Parameterized.Parameters(name = "id {0} sell {1} -> tax {2}")
		public static Collection<Object[]> rows()
		{
			return Arrays.asList(new Object[][]{
				{NON_EXEMPT, 0L, 0L},
				{NON_EXEMPT, 49L, 0L},
				{NON_EXEMPT, 50L, 1L},
				{NON_EXEMPT, 99L, 1L},
				{NON_EXEMPT, 999L, 19L},
				{NON_EXEMPT, 1_100L, 22L},
				{NON_EXEMPT, 1_000_000L, 20_000L},
				{NON_EXEMPT, 249_999_999L, 4_999_999L},
				{NON_EXEMPT, 250_000_000L, 5_000_000L},
				{NON_EXEMPT, 300_000_000L, 5_000_000L},
				{NON_EXEMPT, 2_147_483_647L, 5_000_000L},
				{13190, 10_000_000L, 0L},
			});
		}

		private final int itemId;
		private final long sellPrice;
		private final long expectedTax;

		public TaxRows(int itemId, long sellPrice, long expectedTax)
		{
			this.itemId = itemId;
			this.sellPrice = sellPrice;
			this.expectedTax = expectedTax;
		}

		@Test
		public void taxMatchesExpected()
		{
			assertEquals(expectedTax, GeTax.tax(itemId, sellPrice));
		}
	}

	public static class ExemptList
	{
		@Test
		public void everyResearchR1IdIsExempt()
		{
			for (int id : EXEMPT_IDS)
			{
				assertTrue("expected exempt: " + id, GeTax.isExempt(id));
			}
		}

		@Test
		public void nonExemptIdIsNotExempt()
		{
			assertFalse(GeTax.isExempt(NON_EXEMPT));
		}
	}
}
