package com.osrsmerch;

import com.google.inject.Provides;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;

@Slf4j
@PluginDescriptor(
	name = "OSRS Merch",
	description = "Ranks Grand Exchange flips by realistic profit",
	tags = {"ge", "grand exchange", "flipping", "merching", "prices"}
)
public class MerchPlugin extends Plugin
{
	@Override
	protected void startUp()
	{
		log.info("OSRS Merch started");
	}

	@Override
	protected void shutDown()
	{
		log.info("OSRS Merch stopped");
	}

	@Provides
	MerchConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(MerchConfig.class);
	}
}
