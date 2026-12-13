package com.osrsmerch;

import com.google.gson.Gson;
import com.google.inject.Provides;
import com.osrsmerch.data.PriceRepository;
import com.osrsmerch.data.WikiPriceClient;
import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.data.model.MarketSnapshot;
import com.osrsmerch.data.model.Timeseries;
import com.osrsmerch.engine.MarginAlerts;
import com.osrsmerch.engine.Opportunity;
import com.osrsmerch.engine.OpportunityEngine;
import com.osrsmerch.engine.RankingSettings;
import com.osrsmerch.flips.AccountStore;
import com.osrsmerch.flips.FlipStore;
import com.osrsmerch.flips.FlipTracker;
import com.osrsmerch.flips.OfferUpdate;
import com.osrsmerch.ui.MerchPanel;
import com.osrsmerch.ui.OpportunityTable.FavouriteRow;
import java.io.File;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.events.AccountHashChanged;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.WorldType;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GrandExchangeOfferChanged;
import net.runelite.client.Notifier;
import net.runelite.client.RuneLite;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.events.ClientShutdown;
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

	@Inject
	private Notifier notifier;

	private static final int COINS = 995;
	private static final int PLATINUM_TOKEN = 13204;

	private static final Duration FLIP_TICK = Duration.ofSeconds(30);
	private static final Duration SAVE_DEBOUNCE = Duration.ofSeconds(5);
	private static final long UNKNOWN_HASH = -1;
	/** Offer events replayed by the server right after login arrive within this many ticks. */
	private static final int LOGIN_REPLAY_TICKS = 2;
	private static final EnumSet<WorldType> NON_MAIN_WORLD_TYPES = EnumSet.of(WorldType.DEADMAN, WorldType.SEASONAL,
		WorldType.FRESH_START_WORLD, WorldType.BETA_WORLD, WorldType.TOURNAMENT_WORLD, WorldType.NOSAVE_MODE);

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
	/** Executor-thread state: flip tracking for the current account. */
	private FlipTracker tracker;
	private final MarginAlerts marginAlerts = new MarginAlerts();
	private FlipStore flipStore;
	private long accountHash = UNKNOWN_HASH;
	private final AtomicBoolean savePending = new AtomicBoolean();
	/** Client-thread state. */
	private int lastLoginTick = Integer.MIN_VALUE / 2;
	private boolean awaitingLogin;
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
		tracker = new FlipTracker(ZoneId.systemDefault());
		flipStore = new FlipStore(gson, new File(RuneLite.RUNELITE_DIR, "osrs-merch"));
		accountHash = UNKNOWN_HASH;

		panel = new MerchPanel(config, configManager, executor, itemManager,
			capital -> runSafely(() -> setManualCapital(capital)),
			() -> runSafely(() ->
			{
				repository.refreshNow();
				pollTick();
			}),
			this::toggleFavourite,
			this::openDetail,
			this::setThreshold,
			() -> setPanelVisible(true),
			() -> setPanelVisible(false));

		navButton = NavigationButton.builder()
			.tooltip("OSRS Merch")
			.icon(ImageUtil.loadImageResource(MerchPlugin.class, "icon.png"))
			.priority(7)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);

		tasks.add(executor.scheduleWithFixedDelay(this::flipTick, FLIP_TICK.toSeconds(), FLIP_TICK.toSeconds(),
			TimeUnit.SECONDS));

		loggedIn = client.getGameState() == GameState.LOGGED_IN;
		awaitingLogin = !loggedIn;
		long startHash = loggedIn ? client.getAccountHash() : UNKNOWN_HASH;
		runSafely(() ->
		{
			if (startHash != UNKNOWN_HASH)
			{
				switchAccount(startHash);
				tracker.startSession(clock.instant());
			}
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
		if (panel != null)
		{
			panel.stop();
		}
		// EDT: submit only, never wait on I/O. On client exit ClientShutdown.waitFor does the waiting.
		executor.submit(this::saveNow);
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
		boolean login = loggedIn && awaitingLogin;
		if (loginScreen)
		{
			awaitingLogin = true;
		}
		else if (login)
		{
			awaitingLogin = false;
			lastLoginTick = client.getTickCount();
		}
		long hash = login ? client.getAccountHash() : UNKNOWN_HASH;
		runSafely(() ->
		{
			if (loginScreen)
			{
				inventoryValue = null;
				bankValue = null;
				saveNow();
			}
			if (login)
			{
				switchAccount(hash);
				tracker.startSession(clock.instant());
			}
			updatePolling();
			rerank();
		});
	}

	@Subscribe
	public void onAccountHashChanged(AccountHashChanged event)
	{
		long hash = client.getAccountHash();
		runSafely(() ->
		{
			inventoryValue = null;
			bankValue = null;
			switchAccount(hash);
			rerank();
		});
	}

	/** Client thread: copies the offer into plain data and hands it to the executor. */
	@Subscribe
	public void onGrandExchangeOfferChanged(GrandExchangeOfferChanged event)
	{
		GrandExchangeOffer offer = event.getOffer();
		GameState state = client.getGameState();
		boolean inGame = state == GameState.LOGGED_IN;
		if (offer.getState() == GrandExchangeOfferState.EMPTY && !inGame)
		{
			return;
		}
		if (client.getEnvironment() != 0 || !Collections.disjoint(client.getWorldType(), NON_MAIN_WORLD_TYPES))
		{
			return;
		}
		boolean replay = !inGame || client.getTickCount() <= lastLoginTick + LOGIN_REPLAY_TICKS;
		OfferUpdate update = new OfferUpdate(event.getSlot(), offer.getItemId(),
			OfferUpdate.State.valueOf(offer.getState().name()), offer.getPrice(), offer.getTotalQuantity(),
			offer.getQuantitySold(), offer.getSpent(), replay);
		long hash = client.getAccountHash();
		executor.execute(() ->
		{
			try
			{
				if (hash == UNKNOWN_HASH)
				{
					return;
				}
				// Replays can precede the LOGGED_IN handler: load this account first so they hit its store.
				switchAccount(hash);
				if (tracker.onOffer(update, Instant.now()))
				{
					scheduleSave();
					rerank();
				}
			}
			catch (RuntimeException e)
			{
				log.warn("OSRS Merch offer tracking failed", e);
			}
		});
	}

	@Subscribe
	public void onClientShutdown(ClientShutdown event)
	{
		event.waitFor(executor.submit(this::saveNow));
	}

	/** Executor thread only. Saves the current account, loads the new one, drops detected capital (FR-038). */
	private void switchAccount(long newHash)
	{
		if (newHash == UNKNOWN_HASH || newHash == accountHash)
		{
			return;
		}
		saveNow();
		Instant now = clock.instant();
		accountHash = newHash;
		AccountStore loaded = flipStore.load(newHash, now);
		tracker.load(loaded, now);
		inventoryValue = null;
		bankValue = null;
		marginAlerts.reset();
	}

	/**
	 * Executor thread only. Before an account is loaded the value lives in memory for this run only;
	 * afterwards it belongs to the account store (never ConfigManager).
	 */
	private void setManualCapital(Long capital)
	{
		if (accountHash == UNKNOWN_HASH)
		{
			manualCapital = capital;
		}
		else if (tracker.setManualCapital(capital))
		{
			scheduleSave();
		}
		rerank();
	}

	/** At most one write per debounce window after a change. */
	private void scheduleSave()
	{
		if (savePending.compareAndSet(false, true))
		{
			executor.schedule(() ->
			{
				savePending.set(false);
				saveNow();
			}, SAVE_DEBOUNCE.toMillis(), TimeUnit.MILLISECONDS);
		}
	}

	/** Writes the current account; never throws. Logs no account hash or path. */
	private void saveNow()
	{
		try
		{
			FlipTracker t = tracker;
			FlipStore s = flipStore;
			long hash = accountHash;
			if (t != null && s != null && hash != UNKNOWN_HASH)
			{
				s.save(hash, t.snapshotForSave(), clock.instant());
			}
		}
		catch (RuntimeException e)
		{
			log.warn("OSRS Merch save failed: {}", e.getClass().getSimpleName());
		}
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

	/** Favourite star or detail checkbox: flips the item, saves and re-ranks. */
	private void toggleFavourite(int itemId)
	{
		runSafely(() ->
		{
			tracker.toggleFavourite(itemId);
			scheduleSave();
			rerank();
		});
	}

	private void setThreshold(int itemId, Long gp)
	{
		runSafely(() ->
		{
			if (tracker.setThreshold(itemId, gp))
			{
				scheduleSave();
				updatePolling();
				rerank();
			}
		});
	}

	/** Row click: shows the detail view at once, then loads history off the EDT (cached 5 min). */
	private void openDetail(int itemId)
	{
		runSafely(() ->
		{
			MerchPanel target = panel;
			if (target == null)
			{
				return;
			}
			FlipTracker.View view = tracker.view();
			Opportunity o = engine.evaluate(itemId, repository.snapshot(), buildSettings(), view.getBoughtInWindow(),
				clock.instant()).orElse(null);
			if (o == null)
			{
				return;
			}
			boolean favourite = view.getFavourites().contains(itemId);
			Long threshold = view.getThresholds().get(itemId);
			SwingUtilities.invokeLater(() -> target.showDetail(o, favourite, threshold));
			try
			{
				Timeseries fiveMin = repository.timeseries(itemId, "5m");
				Timeseries daily = repository.timeseries(itemId, "24h");
				SwingUtilities.invokeLater(() -> target.showHistory(itemId, fiveMin, daily));
			}
			catch (IOException e)
			{
				log.debug("OSRS Merch history unavailable: {}", e.getClass().getSimpleName());
				SwingUtilities.invokeLater(() -> target.showHistoryUnavailable(itemId));
			}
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

	/** Executor thread only. Polls while logged in, auto refresh is on and the panel is visible or margin alerts are armed. */
	private void updatePolling()
	{
		boolean alerting = config.marginAlert().isEnabled() && tracker != null
			&& !tracker.view().getThresholds().isEmpty();
		boolean active = loggedIn && config.autoRefresh() && (panelVisible || alerting);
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

	/** Expires elapsed buy-limit windows and republishes the flips view while logged in. */
	private void flipTick()
	{
		try
		{
			MerchPanel target = panel;
			if (loggedIn && target != null && tracker != null)
			{
				tracker.tick(clock.instant());
				pushFlips(target);
			}
		}
		catch (RuntimeException e)
		{
			log.warn("OSRS Merch flip tick failed", e);
		}
	}

	private void pushFlips(MerchPanel target)
	{
		FlipTracker.View view = tracker.view();
		Map<Integer, ItemMeta> items = repository.snapshot().getItems();
		SwingUtilities.invokeLater(() -> target.updateFlips(view, items));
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
		tracker.tick(clock.instant());
		RankingSettings.CapitalResolution capital = resolveCapital();
		RankingSettings settings = buildSettings(capital);
		FlipTracker.View view = tracker.view();
		List<Opportunity> ranked = engine.rank(snapshot, settings, view.getBoughtInWindow(), clock.instant());
		List<FavouriteRow> favourites = new ArrayList<>();
		Map<Integer, Opportunity> evaluated = new HashMap<>();
		for (int id : view.getFavourites())
		{
			ItemMeta meta = snapshot.getItems().get(id);
			Opportunity o = engine.evaluate(id, snapshot, settings, view.getBoughtInWindow(), clock.instant())
				.orElse(null);
			favourites.add(new FavouriteRow(id, meta == null ? null : meta.getName(), o));
			evaluated.put(id, o);
		}
		checkMarginAlerts(view, evaluated, snapshot.isOffline(), settings);
		OpportunityEngine.EmptyReason reason = OpportunityEngine.emptyReason(snapshot, settings);
		SwingUtilities.invokeLater(() -> target.update(snapshot, favourites, ranked, reason, capital));
		pushFlips(target);
	}

	/** Executor thread only. Fires one notification per favourite whose margin newly reached its threshold. */
	private void checkMarginAlerts(FlipTracker.View view, Map<Integer, Opportunity> evaluated, boolean offline,
		RankingSettings settings)
	{
		Map<Integer, Long> thresholds = view.getThresholds();
		Map<Integer, Long> profits = MarginAlerts.alertableProfits(evaluated, offline, settings.getMaxStaleness());
		for (int id : marginAlerts.check(thresholds, profits))
		{
			notifier.notify(config.marginAlert(),
				MarginAlerts.message(evaluated.get(id).getItem().getName(), profits.get(id), thresholds.get(id)));
		}
	}

	private RankingSettings.CapitalResolution resolveCapital()
	{
		Long manual = accountHash == UNKNOWN_HASH ? manualCapital : tracker.getManualCapital();
		return RankingSettings.resolveCapital(manual, inventoryValue, bankValue);
	}

	private RankingSettings buildSettings()
	{
		return buildSettings(resolveCapital());
	}

	private RankingSettings buildSettings(RankingSettings.CapitalResolution capital)
	{
		return RankingSettings.builder()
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
