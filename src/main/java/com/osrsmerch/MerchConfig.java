package com.osrsmerch;

import com.osrsmerch.engine.RankingSettings;
import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.config.Notification;
import net.runelite.client.config.Range;
import net.runelite.client.config.Units;

@ConfigGroup(MerchConfig.GROUP)
public interface MerchConfig extends Config
{
	String GROUP = "osrsmerch";

	@ConfigSection(name = "Refresh", description = "Price refresh behaviour", position = 0)
	String REFRESH_SECTION = "refresh";

	@ConfigSection(name = "Ranking", description = "How flips are scored", position = 1)
	String RANKING_SECTION = "ranking";

	@ConfigSection(name = "Filters", description = "Which items are shown", position = 2)
	String FILTERS_SECTION = "filters";

	@ConfigSection(name = "Watchlist", description = "Favourite margin alerts", position = 3)
	String WATCHLIST_SECTION = "watchlist";

	@ConfigItem(
		keyName = "autoRefresh",
		name = "Auto refresh",
		description = "Refresh prices automatically while the panel is open",
		section = REFRESH_SECTION,
		position = 0
	)
	default boolean autoRefresh()
	{
		return true;
	}

	@Range(min = 1, max = 100)
	@Units(Units.PERCENT)
	@ConfigItem(
		keyName = "fillSharePercent",
		name = "Fill share",
		description = "Share of an item's trade volume you expect to fill",
		section = RANKING_SECTION,
		position = 0
	)
	default int fillSharePercent()
	{
		return 10;
	}

	@Range(min = 1, max = 1440)
	@ConfigItem(
		keyName = "maxStalenessMinutes",
		name = "Max staleness (min)",
		description = "Ignore prices older than this many minutes",
		section = RANKING_SECTION,
		position = 1
	)
	default int maxStalenessMinutes()
	{
		return 30;
	}

	@Range(min = 1, max = 1440)
	@ConfigItem(
		keyName = "warnAgeMinutes",
		name = "Warn age (min)",
		description = "Warn when prices are older than this many minutes",
		section = RANKING_SECTION,
		position = 2
	)
	default int warnAgeMinutes()
	{
		return 10;
	}

	@Range(min = 0, max = 8)
	@ConfigItem(
		keyName = "freeSlots",
		name = "Free slots",
		description = "Number of free Grand Exchange slots",
		hidden = true
	)
	default int freeSlots()
	{
		return 8;
	}

	@ConfigItem(
		keyName = "minPrice",
		name = "Min price",
		description = "Hide items cheaper than this (0 = off)",
		section = FILTERS_SECTION,
		position = 0
	)
	default int minPrice()
	{
		return 0;
	}

	@ConfigItem(
		keyName = "maxPrice",
		name = "Max price",
		description = "Hide items pricier than this (0 = off)",
		section = FILTERS_SECTION,
		position = 1
	)
	default int maxPrice()
	{
		return 0;
	}

	@ConfigItem(
		keyName = "minVolume",
		name = "Min volume",
		description = "Hide items with lower trade volume",
		section = FILTERS_SECTION,
		position = 2
	)
	default int minVolume()
	{
		return 1000;
	}

	@ConfigItem(
		keyName = "minRoiPercent",
		name = "Min ROI %",
		description = "Hide items with lower return on investment",
		section = FILTERS_SECTION,
		position = 3
	)
	default double minRoiPercent()
	{
		return 0.0;
	}

	@ConfigItem(
		keyName = "membership",
		name = "Membership",
		description = "Show all items, members-only items or free-to-play items",
		section = FILTERS_SECTION,
		position = 4
	)
	default RankingSettings.Membership membership()
	{
		return RankingSettings.Membership.ALL;
	}

	@ConfigItem(
		keyName = "hiddenItems",
		name = "Hidden items",
		description = "Comma-separated item names to hide (case-insensitive)",
		section = FILTERS_SECTION,
		position = 5
	)
	default String hiddenItems()
	{
		return "";
	}

	@ConfigItem(
		keyName = "marginAlert",
		name = "Margin alert",
		description = "Notify when a favourite's margin reaches its threshold",
		section = WATCHLIST_SECTION,
		position = 0
	)
	default Notification marginAlert()
	{
		return Notification.OFF;
	}

	@ConfigItem(
		keyName = "sort",
		name = "Sort",
		description = "Sort order of the ranked list",
		hidden = true
	)
	default RankingSettings.SortKey sort()
	{
		return RankingSettings.SortKey.SCORE;
	}
}
