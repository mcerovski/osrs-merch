package com.osrsmerch.ui;

import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.flips.FlipTracker;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.Timer;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;
import net.runelite.client.util.QuantityFormatter;

/**
 * Flips tab: realized profit and active buy-limit windows. Information only.
 * All methods must be called on the EDT.
 */
public class FlipsPanel extends JPanel
{
	private static final int COUNTDOWN_REFRESH_MS = 30_000;

	private final JLabel session = valueLabel();
	private final JLabel today = valueLabel();
	private final JLabel allTime = valueLabel();
	private final JPanel windowList = new JPanel();
	private final Timer countdownTimer;

	private FlipTracker.View lastView;
	private Map<Integer, ItemMeta> lastItems = Map.of();

	public FlipsPanel()
	{
		setLayout(new BorderLayout(0, 4));
		setBackground(ColorScheme.DARK_GRAY_COLOR);

		JPanel profit = new JPanel();
		profit.setLayout(new BoxLayout(profit, BoxLayout.Y_AXIS));
		profit.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		profit.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
		profit.add(profitRow("Session", session));
		profit.add(profitRow("Today", today));
		profit.add(profitRow("All time", allTime));

		windowList.setLayout(new BoxLayout(windowList, BoxLayout.Y_AXIS));
		windowList.setBackground(ColorScheme.DARK_GRAY_COLOR);

		add(profit, BorderLayout.NORTH);
		add(windowList, BorderLayout.CENTER);

		countdownTimer = new Timer(COUNTDOWN_REFRESH_MS, e -> render());
		countdownTimer.start();
		render();
	}

	@Override
	public Dimension getPreferredSize()
	{
		return new Dimension(OpportunityTable.WIDTH, super.getPreferredSize().height);
	}

	/** Publish a new view; names and limits come from {@code items}. */
	public void update(FlipTracker.View view, Map<Integer, ItemMeta> items)
	{
		lastView = view;
		lastItems = items;
		render();
	}

	/** Stops the countdown timer; call on plugin shutdown. */
	public void stop()
	{
		countdownTimer.stop();
	}

	private void render()
	{
		if (lastView == null)
		{
			setProfit(session, 0);
			setProfit(today, 0);
			setProfit(allTime, 0);
			windowList.removeAll();
			addNote("No active buy limits.");
		}
		else
		{
			FlipTracker.ProfitSummary s = lastView.getSummary();
			setProfit(session, s.getSession());
			setProfit(today, s.getToday());
			setProfit(allTime, s.getAllTime());
			renderWindows(lastView.getWindows());
		}
		windowList.revalidate();
		windowList.repaint();
	}

	private void renderWindows(List<FlipTracker.ActiveWindow> windows)
	{
		windowList.removeAll();
		Instant now = Instant.now();
		windows.stream()
			.filter(w -> w.getResetsAt().isAfter(now))
			.sorted(Comparator.comparing(FlipTracker.ActiveWindow::getResetsAt))
			.forEach(w -> windowList.add(windowRow(w, now)));
		if (windowList.getComponentCount() == 0)
		{
			addNote("No active buy limits.");
		}
	}

	private JPanel windowRow(FlipTracker.ActiveWindow w, Instant now)
	{
		ItemMeta meta = lastItems.get(w.getItemId());
		String name = meta != null ? meta.getName() : "Item " + w.getItemId();
		String limit = meta != null && meta.getBuyLimit() != null
			? QuantityFormatter.formatNumber(meta.getBuyLimit()) : "—";

		JPanel row = new JPanel();
		row.setLayout(new BoxLayout(row, BoxLayout.Y_AXIS));
		row.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		row.setBorder(BorderFactory.createCompoundBorder(
			BorderFactory.createMatteBorder(0, 0, 2, 0, ColorScheme.DARK_GRAY_COLOR),
			BorderFactory.createEmptyBorder(4, 8, 4, 8)));

		JLabel nameLabel = new JLabel(name);
		nameLabel.setFont(FontManager.getRunescapeSmallFont());
		nameLabel.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		JLabel detail = new JLabel(QuantityFormatter.formatNumber(w.getBought()) + " / " + limit
			+ "  ·  resets in " + formatRemaining(Duration.between(now, w.getResetsAt())));
		detail.setFont(FontManager.getRunescapeSmallFont());
		detail.setForeground(ColorScheme.LIGHT_GRAY_COLOR.darker());
		row.add(nameLabel);
		row.add(detail);
		return row;
	}

	/** hh:mm, rounded up so a window never shows 00:00 while still active. */
	static String formatRemaining(Duration remaining)
	{
		long minutes = Math.max(0, (remaining.getSeconds() + 59) / 60);
		return String.format("%02d:%02d", minutes / 60, minutes % 60);
	}

	private void addNote(String text)
	{
		JLabel note = new JLabel(text, SwingConstants.CENTER);
		note.setFont(FontManager.getRunescapeSmallFont());
		note.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		note.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
		windowList.add(note);
	}

	private static JPanel profitRow(String title, JLabel value)
	{
		JPanel row = new JPanel(new BorderLayout());
		row.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		JLabel label = new JLabel(title);
		label.setFont(FontManager.getRunescapeSmallFont());
		label.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		row.add(label, BorderLayout.WEST);
		row.add(value, BorderLayout.EAST);
		return row;
	}

	private static JLabel valueLabel()
	{
		JLabel label = new JLabel("0 gp");
		label.setFont(FontManager.getRunescapeSmallFont());
		return label;
	}

	private static void setProfit(JLabel label, long gp)
	{
		label.setText(QuantityFormatter.formatNumber(gp) + " gp");
		label.setForeground(gp > 0 ? ColorScheme.PROGRESS_COMPLETE_COLOR
			: gp < 0 ? ColorScheme.PROGRESS_ERROR_COLOR : ColorScheme.LIGHT_GRAY_COLOR);
	}
}
