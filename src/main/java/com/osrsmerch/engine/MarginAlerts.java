package com.osrsmerch.engine;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Edge-triggered margin alerts. Margin is after-tax profit per unit. An item alerts once when it
 * rises to or above its threshold after having been observed below it. State is in-memory only.
 */
public class MarginAlerts
{
	private final Map<Integer, Boolean> armed = new HashMap<>();

	public synchronized List<Integer> check(Map<Integer, Long> thresholds, Map<Integer, Long> currentProfitPerUnit)
	{
		armed.keySet().retainAll(thresholds.keySet());

		List<Integer> alerts = new ArrayList<>();
		for (Map.Entry<Integer, Long> entry : thresholds.entrySet())
		{
			Long margin = currentProfitPerUnit.get(entry.getKey());
			if (margin == null)
			{
				continue;
			}
			int itemId = entry.getKey();
			boolean reached = margin >= entry.getValue();
			Boolean wasArmed = armed.get(itemId);
			if (wasArmed == null)
			{
				armed.put(itemId, !reached);
			}
			else if (wasArmed && reached)
			{
				alerts.add(itemId);
				armed.put(itemId, false);
			}
			else if (!wasArmed && !reached)
			{
				armed.put(itemId, true);
			}
		}
		return alerts;
	}

	/**
	 * Profit per unit of the evaluated favourites that may alert. Empty when offline; favourites with
	 * no price (null) or older than maxStaleness are left out (FR-044).
	 */
	public static Map<Integer, Long> alertableProfits(Map<Integer, Opportunity> evaluated, boolean offline,
		Duration maxStaleness)
	{
		Map<Integer, Long> profits = new HashMap<>();
		if (offline)
		{
			return profits;
		}
		for (Map.Entry<Integer, Opportunity> e : evaluated.entrySet())
		{
			Opportunity o = e.getValue();
			if (o != null && o.getAgeSeconds() <= maxStaleness.toSeconds())
			{
				profits.put(e.getKey(), o.getProfitPerUnit());
			}
		}
		return profits;
	}

	/** Notification text; carries item and prices only, no player data. */
	public static String message(String name, long profit, long threshold)
	{
		return name + " margin " + profit + " gp reached " + threshold + " gp";
	}

	public synchronized void reset()
	{
		armed.clear();
	}
}
