package com.osrsmerch.ui;

import com.osrsmerch.MerchConfig;
import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.data.model.MarketSnapshot;
import com.osrsmerch.data.model.Timeseries;
import com.osrsmerch.engine.Opportunity;
import com.osrsmerch.engine.OpportunityEngine.EmptyReason;
import com.osrsmerch.engine.RankingSettings;
import com.osrsmerch.flips.FlipTracker;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.Border;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.game.ItemManager;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.ui.components.materialtabs.MaterialTab;
import net.runelite.client.ui.components.materialtabs.MaterialTabGroup;
import net.runelite.client.util.QuantityFormatter;

/**
 * Root side panel. Renders published values and forwards input; it never ranks or does I/O. Config
 * writes go through the executor, the typed capital value is handed to the supplied callback.
 */
public class MerchPanel extends PluginPanel
{
	private static final int FOOTER_REFRESH_MS = 10_000;
	private static final String CARD_LIST = "list";
	private static final String CARD_DETAIL = "detail";

	private final ConfigManager configManager;
	private final Executor executor;
	private final Consumer<Long> onCapitalChanged;
	private final Runnable onActivate;
	private final Runnable onDeactivate;

	private final JTextField capitalField = new JTextField();
	private final JLabel capitalSource = new JLabel("none");
	private final OpportunityTable table;
	private final ItemDetailPanel detail;
	private final CardLayout cards = new CardLayout();
	private final JPanel cardHost = new JPanel(cards);
	private final JLabel footer = new JLabel();
	private final FlipsPanel flipsPanel = new FlipsPanel();
	private final Timer footerTimer;
	private final Border normalBorder;
	private final Border errorBorder = BorderFactory.createLineBorder(ColorScheme.PROGRESS_ERROR_COLOR);

	private String committedCapitalText = "";
	private MarketSnapshot lastSnapshot = MarketSnapshot.EMPTY;
	/** Item shown in the detail view, or -1 while the list is shown. */
	private int detailItemId = -1;

	/**
	 * @param onCapitalChanged receives the typed manual capital, or null when the field was cleared
	 * @param onRefresh        refresh button clicked
	 * @param onToggleFavourite  item id whose favourite state should flip (row star or detail checkbox)
	 * @param onRowClick         item id of a clicked row; the owner answers with showDetail
	 * @param onThresholdChanged item id and its margin threshold in gp, or null when cleared
	 * @param onActivate       panel became visible
	 * @param onDeactivate     panel was hidden
	 */
	public MerchPanel(MerchConfig config, ConfigManager configManager, Executor executor, ItemManager itemManager,
		Consumer<Long> onCapitalChanged, Runnable onRefresh, Consumer<Integer> onToggleFavourite,
		Consumer<Integer> onRowClick, BiConsumer<Integer, Long> onThresholdChanged, Runnable onActivate,
		Runnable onDeactivate)
	{
		super();
		this.configManager = configManager;
		this.executor = executor;
		this.onCapitalChanged = onCapitalChanged;
		this.onActivate = onActivate;
		this.onDeactivate = onDeactivate;
		this.table = new OpportunityTable(itemManager, onToggleFavourite, onRowClick);
		this.detail = new ItemDetailPanel(itemManager, this::showList,
			on -> onToggleFavourite.accept(detailItemId),
			gp -> onThresholdChanged.accept(detailItemId, gp));
		this.normalBorder = capitalField.getBorder();

		setLayout(new BorderLayout(0, 4));

		JPanel top = new JPanel();
		top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
		top.setBackground(ColorScheme.DARK_GRAY_COLOR);
		top.add(buildInputs(config, onRefresh));
		top.add(new FilterBar(config, configManager, executor));

		footer.setFont(FontManager.getRunescapeSmallFont());
		footer.setBorder(BorderFactory.createEmptyBorder(4, 2, 0, 2));

		JPanel opportunities = new JPanel(new BorderLayout(0, 4));
		opportunities.setBackground(ColorScheme.DARK_GRAY_COLOR);
		opportunities.add(top, BorderLayout.NORTH);
		opportunities.add(table, BorderLayout.CENTER);
		opportunities.add(footer, BorderLayout.SOUTH);

		cardHost.setBackground(ColorScheme.DARK_GRAY_COLOR);
		cardHost.add(opportunities, CARD_LIST);
		cardHost.add(detail, CARD_DETAIL);

		JPanel display = new JPanel(new BorderLayout());
		display.setBackground(ColorScheme.DARK_GRAY_COLOR);
		MaterialTabGroup tabs = new MaterialTabGroup(display);
		MaterialTab opportunitiesTab = new MaterialTab("Opportunities", tabs, cardHost);
		tabs.setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
		tabs.addTab(opportunitiesTab);
		tabs.addTab(new MaterialTab("Flips", tabs, flipsPanel));
		tabs.select(opportunitiesTab);

		add(tabs, BorderLayout.NORTH);
		add(display, BorderLayout.CENTER);

		footerTimer = new Timer(FOOTER_REFRESH_MS, e -> renderFooter());
		renderFooter();
		table.showMessage(message(EmptyReason.NO_DATA));
	}

	private JPanel buildInputs(MerchConfig config, Runnable onRefresh)
	{
		JPanel panel = new JPanel(new GridBagLayout());
		panel.setBackground(ColorScheme.DARK_GRAY_COLOR);
		panel.setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
		int row = 0;

		capitalField.setToolTipText("Capital (e.g. 10m, 250k, 1,000,000). Empty = detected.");
		capitalField.addActionListener(e -> commitCapital());
		capitalField.addFocusListener(new FocusAdapter()
		{
			@Override
			public void focusLost(FocusEvent e)
			{
				commitCapital();
			}
		});
		addRow(panel, row++, "Capital", capitalField);

		capitalSource.setFont(FontManager.getRunescapeSmallFont());
		capitalSource.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		addRow(panel, row++, "Source", capitalSource);

		int slots = Math.max(0, Math.min(8, config.freeSlots()));
		JSpinner spinner = new JSpinner(new SpinnerNumberModel(slots, 0, 8, 1));
		spinner.addChangeListener(e -> write("freeSlots", ((Number) spinner.getValue()).intValue()));
		addRow(panel, row++, "Free slots", spinner);

		JComboBox<RankingSettings.SortKey> sort = new JComboBox<>(RankingSettings.SortKey.values());
		sort.setSelectedItem(config.sort());
		sort.setRenderer(new DefaultListCellRenderer()
		{
			@Override
			public Component getListCellRendererComponent(JList<?> list, Object value, int index,
				boolean selected, boolean focus)
			{
				return super.getListCellRendererComponent(list, sortLabel((RankingSettings.SortKey) value),
					index, selected, focus);
			}
		});
		sort.addActionListener(e -> write("sort", sort.getSelectedItem()));
		addRow(panel, row++, "Sort", sort);

		JButton refresh = new JButton("Refresh");
		refresh.setFocusable(false);
		refresh.addActionListener(e -> onRefresh.run());
		GridBagConstraints c = new GridBagConstraints();
		c.gridx = 0;
		c.gridy = row;
		c.gridwidth = 2;
		c.fill = GridBagConstraints.HORIZONTAL;
		c.insets = new Insets(2, 0, 0, 0);
		panel.add(refresh, c);
		return panel;
	}

	private static void addRow(JPanel panel, int row, String label, JComponent control)
	{
		JLabel text = new JLabel(label);
		text.setFont(FontManager.getRunescapeSmallFont());
		text.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		GridBagConstraints c = new GridBagConstraints();
		c.gridy = row;
		c.insets = new Insets(1, 0, 1, 4);
		c.anchor = GridBagConstraints.WEST;
		panel.add(text, c);

		c.gridx = 1;
		c.weightx = 1;
		c.fill = GridBagConstraints.HORIZONTAL;
		c.insets = new Insets(1, 0, 1, 0);
		panel.add(control, c);
	}

	private static String sortLabel(RankingSettings.SortKey key)
	{
		switch (key)
		{
			case ROI:
				return "ROI";
			case PROFIT_PER_UNIT:
				return "Profit/unit";
			case VOLUME:
				return "Volume";
			default:
				return "Score";
		}
	}

	private void write(String key, Object value)
	{
		executor.execute(() -> configManager.setConfiguration(MerchConfig.GROUP, key, value));
	}

	private void commitCapital()
	{
		String text = capitalField.getText().trim();
		if (text.equals(committedCapitalText))
		{
			capitalField.setBorder(normalBorder);
			return;
		}
		if (text.isEmpty())
		{
			accept(text, null);
			return;
		}
		Long value = parseCapital(text);
		if (value == null)
		{
			// Keep the previous value, flag the input.
			capitalField.setText(committedCapitalText);
			capitalField.setBorder(errorBorder);
			return;
		}
		accept(text, value);
	}

	private void accept(String text, Long value)
	{
		committedCapitalText = text;
		capitalField.setBorder(normalBorder);
		onCapitalChanged.accept(value);
	}

	/** Plain digits/commas parse exactly; k/m/b suffixes via RuneLite. Null when invalid. */
	static Long parseCapital(String input)
	{
		String text = input.replace(",", "").trim();
		try
		{
			long value;
			if (text.matches("\\d+"))
			{
				value = Long.parseLong(text);
			}
			else
			{
				value = QuantityFormatter.parseQuantity(text);
			}
			return value < 0 ? null : value;
		}
		catch (NumberFormatException | ParseException e)
		{
			return null;
		}
	}

	/** Render a published snapshot and ranking. Safe to call from any thread. */
	public void update(MarketSnapshot snapshot, List<OpportunityTable.FavouriteRow> favourites,
		List<Opportunity> opportunities, EmptyReason reason, RankingSettings.CapitalResolution capital)
	{
		if (!SwingUtilities.isEventDispatchThread())
		{
			SwingUtilities.invokeLater(() -> update(snapshot, favourites, opportunities, reason, capital));
			return;
		}
		lastSnapshot = snapshot;
		capitalSource.setText(sourceLabel(capital));
		if (!capitalField.hasFocus())
		{
			String text = capitalText(capital);
			capitalField.setText(text);
			committedCapitalText = text;
			capitalField.setBorder(normalBorder);
		}
		if (opportunities.isEmpty() && favourites.isEmpty())
		{
			table.showMessage(message(reason == null ? EmptyReason.FILTERED : reason));
		}
		else
		{
			table.update(favourites, opportunities, snapshot.isOffline());
		}
		renderFooter();
	}

	/** Replace the list with the detail view in its loading state. Safe to call from any thread. */
	public void showDetail(Opportunity o, boolean favourite, Long threshold)
	{
		if (!SwingUtilities.isEventDispatchThread())
		{
			SwingUtilities.invokeLater(() -> showDetail(o, favourite, threshold));
			return;
		}
		detailItemId = o.getItem().getId();
		detail.showItem(o.getItem(), o.getBuyAt(), o.getSellAt(), o.getProfitPerUnit(), favourite, threshold);
		detail.showLoading();
		cards.show(cardHost, CARD_DETAIL);
	}

	/** Charts for the open detail view; ignored when another item (or the list) is showing. */
	public void showHistory(int itemId, Timeseries fiveMin, Timeseries daily)
	{
		if (!SwingUtilities.isEventDispatchThread())
		{
			SwingUtilities.invokeLater(() -> showHistory(itemId, fiveMin, daily));
			return;
		}
		if (itemId == detailItemId)
		{
			detail.showHistory(fiveMin, daily);
		}
	}

	/** History failed to load; only the detail view is affected. */
	public void showHistoryUnavailable(int itemId)
	{
		if (!SwingUtilities.isEventDispatchThread())
		{
			SwingUtilities.invokeLater(() -> showHistoryUnavailable(itemId));
			return;
		}
		if (itemId == detailItemId)
		{
			detail.showUnavailable();
		}
	}

	private void showList()
	{
		detailItemId = -1;
		cards.show(cardHost, CARD_LIST);
	}

	/** Render the flip tracker view. Safe to call from any thread. */
	public void updateFlips(FlipTracker.View view, Map<Integer, ItemMeta> items)
	{
		if (!SwingUtilities.isEventDispatchThread())
		{
			SwingUtilities.invokeLater(() -> updateFlips(view, items));
			return;
		}
		flipsPanel.update(view, items);
	}

	/** Stops panel timers; call on plugin shutdown. */
	public void stop()
	{
		if (!SwingUtilities.isEventDispatchThread())
		{
			SwingUtilities.invokeLater(this::stop);
			return;
		}
		footerTimer.stop();
		flipsPanel.stop();
	}

	/** Text the capital field shows for a resolution: the stored manual value, else empty. */
	static String capitalText(RankingSettings.CapitalResolution capital)
	{
		return capital.getSource() == RankingSettings.CapitalSource.MANUAL
			? QuantityFormatter.formatNumber(capital.getCapital()) : "";
	}

	private static String sourceLabel(RankingSettings.CapitalResolution capital)
	{
		switch (capital.getSource())
		{
			case MANUAL:
				return "manual";
			case DETECTED:
				return capital.isBankKnown() ? "detected" : "detected (bank not seen yet)";
			default:
				return "none";
		}
	}

	static String message(EmptyReason reason)
	{
		switch (reason)
		{
			case NO_DATA:
				return "Price data could not be loaded. Retrying...";
			case NO_SLOTS:
				return "All GE slots are in use.";
			case NO_CAPITAL:
				return "Enter capital or log in.";
			case CAPITAL_TOO_LOW:
				return "Capital too low for any suggestion.";
			default:
				return "No items match the filters.";
		}
	}

	/** Re-renders from the last published snapshot only. */
	private void renderFooter()
	{
		MarketSnapshot s = lastSnapshot;
		String status;
		Color color = ColorScheme.LIGHT_GRAY_COLOR;
		if (s == MarketSnapshot.EMPTY)
		{
			status = "loading";
		}
		else if (s.isFromCache())
		{
			status = "cached - offline";
			color = ColorScheme.PROGRESS_INPROGRESS_COLOR;
		}
		else if (s.getLastError() != null)
		{
			status = "error: " + shorten(s.getLastError());
			color = ColorScheme.PROGRESS_ERROR_COLOR;
		}
		else
		{
			status = "live";
		}
		footer.setForeground(color);
		footer.setText("Prices: " + age(s.getLatestFetchedAt()) + " ago · " + status);
	}

	private static String shorten(String reason)
	{
		return reason.length() <= 30 ? reason : reason.substring(0, 29) + "…";
	}

	private static String age(Instant fetchedAt)
	{
		if (fetchedAt == null)
		{
			return "--";
		}
		long seconds = Math.max(0, Duration.between(fetchedAt, Instant.now()).getSeconds());
		if (seconds < 60)
		{
			return seconds + "s";
		}
		if (seconds < 3600)
		{
			return (seconds / 60) + "m";
		}
		return (seconds / 3600) + "h " + ((seconds % 3600) / 60) + "m";
	}

	@Override
	public void onActivate()
	{
		renderFooter();
		footerTimer.start();
		onActivate.run();
	}

	@Override
	public void onDeactivate()
	{
		footerTimer.stop();
		onDeactivate.run();
	}
}
