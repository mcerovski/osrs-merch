package com.osrsmerch;

import com.google.gson.Gson;
import com.google.inject.Provides;
import com.osrsmerch.data.PriceRepository;
import com.osrsmerch.data.WikiPriceClient;
import com.osrsmerch.data.model.MarketSnapshot;
import com.osrsmerch.engine.Opportunity;
import com.osrsmerch.engine.OpportunityEngine;
import com.osrsmerch.engine.RankingSettings;
import com.osrsmerch.ui.MerchPanel;
import java.io.File;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.events.AccountHashChanged;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.events.GameStateChanged;
import net.runelite.client.RuneLite;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.util.ImageUtil;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;

@Slf4j
@PluginDescriptor(
	name = "OSRS Merch",
	description = "Ranks Grand Exchange flips by realistic profit",
	tags = {"ge", "grand exchange", "flipping", "merching", "prices"}
)
public class MerchPlugin extends Plugin
{
	@Inject
	private OkHttpClient okHttpClient;

	@Inject
	private Gson gson;

	@Inject
	private ScheduledExecutorService executor;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private ItemManager itemManager;

	@Inject
	private ConfigManager configManager;

	@Inject
	private MerchConfig config;

	@Inject
	private Client client;

	private static final int COINS = 995;
	private static final int PLATINUM_TOKEN = 13204;

	private final Clock clock = Clock.systemUTC();
	/** Scheduled tasks owned by the plugin; cancelled on shutdown. */
	private final List<ScheduledFuture<?>> tasks = new CopyOnWriteArrayList<>();

	private PriceRepository repository;
	private OpportunityEngine engine;
	private MerchPanel panel;
	private NavigationButton navButton;
	/** Executor-thread state: typed manual capital (null = none) and the active poll task. */
	private Long manualCapital;
	/** Executor-thread state: detected coin value of inventory / bank (null = unknown). Never logged or persisted. */
	private Long inventoryValue;
	private Long bankValue;
	private ScheduledFuture<?> pollFuture;
	/** Inputs to the polling decision; written on whichever thread learns of the change. */
	private volatile boolean loggedIn;
	private volatile boolean panelVisible;

	@Override
	protected void startUp()
	{
		WikiPriceClient wiki = new WikiPriceClient(WikiPriceClient.httpClient(okHttpClient), gson,
			HttpUrl.get(WikiPriceClient.DEFAULT_BASE_URL));
		repository = new PriceRepository(wiki, gson, new File(RuneLite.RUNELITE_DIR, "osrs-merch/cache"), clock);
		engine = new OpportunityEngine(new Random());

		panel = new MerchPanel(config, configManager, executor, itemManager,
			capital ->
			{
				manualCapital = capital;
				executor.execute(this::rerank);
			},
			() -> executor.execute(() ->
			{
				repository.refreshNow();
				rerank();
			}),
			() -> { },
			() -> { });

		navButton = NavigationButton.builder()
			.tooltip("OSRS Merch")
			.icon(ImageUtil.loadImageResource(MerchPlugin.class, "icon.png"))
			.priority(7)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);

		loggedIn = client.getGameState() == GameState.LOGGED_IN;
		runSafely(() ->
		{
			repository.loadCache();
			rerank();
		});
		log.info("OSRS Merch started");
	}

	@Override
	protected void shutDown()
	{
		panelVisible = false;
		runSafely(this::updatePolling);
		tasks.forEach(t -> t.cancel(false));
		tasks.clear();
		if (navButton != null)
		{
			clientToolbar.removeNavigation(navButton);
			navButton = null;
		}
		panel = null;
		log.info("OSRS Merch stopped");
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (MerchConfig.GROUP.equals(event.getGroup()))
		{
			runSafely(() ->
			{
				updatePolling();
				rerank();
			});
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		loggedIn = event.getGameState() == GameState.LOGGED_IN;
		boolean loginScreen = event.getGameState() == GameState.LOGIN_SCREEN;
		runSafely(() ->
		{
			if (loginScreen)
			{
				inventoryValue = null;
				bankValue = null;
			}
			updatePolling();
			rerank();
		});
	}

	@Subscribe
	public void onAccountHashChanged(AccountHashChanged event)
	{
		runSafely(() ->
		{
			inventoryValue = null;
			bankValue = null;
			rerank();
		});
	}

	/** Client thread: computes the container total locally; the executor owns the fields. */
	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged event)
	{
		int id = event.getContainerId();
		boolean inventory = id == InventoryID.INV;
		if (!inventory && id != InventoryID.BANK)
		{
			return;
		}
		long coins = 0;
		long tokens = 0;
		ItemContainer container = event.getItemContainer();
		if (container != null)
		{
			for (Item item : container.getItems())
			{
				if (item.getId() == COINS)
				{
					coins += item.getQuantity();
				}
				else if (item.getId() == PLATINUM_TOKEN)
				{
					tokens += item.getQuantity();
				}
			}
		}
		long v = RankingSettings.coinValue(coins, tokens);
		runSafely(() ->
		{
			if (inventory)
			{
				inventoryValue = v;
			}
			else
			{
				bankValue = v;
			}
			rerank();
		});
	}

	private void setPanelVisible(boolean visible)
	{
		panelVisible = visible;
		runSafely(this::updatePolling);
	}

	/** Runs on the executor; logs instead of letting a failure escape. */
	private void runSafely(Runnable task)
	{
		executor.execute(() ->
		{
			try
			{
				task.run();
			}
			catch (RuntimeException e)
			{
				log.warn("OSRS Merch task failed", e);
			}
		});
	}

	/** Executor thread only. Polls while logged in, auto refresh is on and the panel is visible. */
	private void updatePolling()
	{
		boolean active = loggedIn && panelVisible && config.autoRefresh();
		if (active && pollFuture == null)
		{
			pollFuture = executor.scheduleWithFixedDelay(this::pollTick, 0, 10, TimeUnit.SECONDS);
			tasks.add(pollFuture);
		}
		else if (!active && pollFuture != null)
		{
			pollFuture.cancel(false);
			tasks.remove(pollFuture);
			pollFuture = null;
		}
	}

	private void pollTick()
	{
		try
		{
			while (repository.poll())
			{
				rerank();
			}
		}
		catch (RuntimeException e)
		{
			log.warn("OSRS Merch poll failed", e);
		}
	}

	/** Executor thread only. Ranks the current snapshot and publishes it to the panel. */
	private void rerank()
	{
		MerchPanel target = panel;
		if (target == null)
		{
			return;
		}
		MarketSnapshot snapshot = repository.snapshot();
		RankingSettings.CapitalResolution capital = RankingSettings.resolveCapital(manualCapital, inventoryValue, bankValue);
		RankingSettings settings = RankingSettings.builder()
			.capital(capital.getCapital())
			.capitalSource(capital.getSource())
			.bankKnown(capital.isBankKnown())
			.freeSlots(config.freeSlots())
			.fillShare(config.fillSharePercent() / 100.0)
			.minPrice(config.minPrice())
			.maxPrice(config.maxPrice())
			.minVolume4h(config.minVolume())
			.minRoi(config.minRoiPercent() / 100.0)
			.membership(config.membership())
			.maxStaleness(Duration.ofMinutes(config.maxStalenessMinutes()))
			.warnAge(Duration.ofMinutes(config.warnAgeMinutes()))
			.hiddenNames(hiddenNames())
			.sort(config.sort())
			.build();
		List<Opportunity> ranked = engine.rank(snapshot, settings, Map.of(), clock.instant());
		OpportunityEngine.EmptyReason reason = OpportunityEngine.emptyReason(snapshot, settings);
		SwingUtilities.invokeLater(() -> target.update(snapshot, ranked, reason, capital));
	}

	private Set<String> hiddenNames()
	{
		return Arrays.stream(config.hiddenItems().split(","))
			.map(String::trim)
			.filter(s -> !s.isEmpty())
			.collect(Collectors.toSet());
	}

	@Provides
	MerchConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(MerchConfig.class);
	}
}
