package com.osrsmerch.ui;

import com.osrsmerch.MerchConfig;
import com.osrsmerch.engine.RankingSettings;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.concurrent.Executor;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;

/**
 * Collapsible filter controls. Initial values come from {@link MerchConfig}; edits write the same
 * keys through {@link ConfigManager} (one source of truth). The write is handed to the executor so
 * the EDT never touches config storage; the resulting {@code ConfigChanged} event triggers the
 * re-rank elsewhere. Construct and use on the EDT.
 */
public class FilterBar extends JPanel
{
	private final ConfigManager configManager;
	private final Executor executor;
	private final JPanel body = new JPanel(new GridBagLayout());
	private final JButton header = new JButton();
	private int row;

	public FilterBar(MerchConfig config, ConfigManager configManager, Executor executor)
	{
		this.configManager = configManager;
		this.executor = executor;
		setLayout(new BorderLayout());
		setBackground(ColorScheme.DARK_GRAY_COLOR);

		header.setFont(FontManager.getRunescapeSmallFont());
		header.setHorizontalAlignment(JButton.LEFT);
		header.setFocusable(false);
		header.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		header.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		header.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
		header.addActionListener(e -> setExpanded(!body.isVisible()));

		body.setBackground(ColorScheme.DARK_GRAY_COLOR);
		body.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));

		addIntRow("Min price", "minPrice", config.minPrice(), 0, Integer.MAX_VALUE);
		addIntRow("Max price", "maxPrice", config.maxPrice(), 0, Integer.MAX_VALUE);
		addIntRow("Min volume", "minVolume", config.minVolume(), 0, Integer.MAX_VALUE);
		addRoiRow(config.minRoiPercent());
		addMembershipRow(config.membership());
		addIntRow("Max age (min)", "maxStalenessMinutes", config.maxStalenessMinutes(), 1, 1440);
		addHiddenRow(config.hiddenItems());

		add(header, BorderLayout.NORTH);
		add(body, BorderLayout.CENTER);
		setExpanded(false);
	}

	@Override
	public Dimension getPreferredSize()
	{
		return new Dimension(OpportunityTable.WIDTH, super.getPreferredSize().height);
	}

	@Override
	public Dimension getMaximumSize()
	{
		return new Dimension(OpportunityTable.WIDTH, super.getMaximumSize().height);
	}

	public void setExpanded(boolean expanded)
	{
		body.setVisible(expanded);
		header.setText((expanded ? "▾ " : "▸ ") + "Filters");
		revalidate();
		repaint();
	}

	private void addIntRow(String label, String key, int value, int min, int max)
	{
		int initial = Math.max(min, Math.min(max, value));
		JSpinner spinner = new JSpinner(new SpinnerNumberModel(initial, min, max, 1));
		spinner.addChangeListener(e -> write(key, ((Number) spinner.getValue()).intValue()));
		addRow(label, spinner);
	}

	private void addRoiRow(double value)
	{
		JSpinner spinner = new JSpinner(new SpinnerNumberModel(Math.max(0.0, value), 0.0, 100000.0, 0.5));
		spinner.addChangeListener(e -> write("minRoiPercent", ((Number) spinner.getValue()).doubleValue()));
		addRow("Min ROI %", spinner);
	}

	private void addMembershipRow(RankingSettings.Membership value)
	{
		JComboBox<RankingSettings.Membership> combo = new JComboBox<>(RankingSettings.Membership.values());
		combo.setSelectedItem(value);
		combo.addActionListener(e -> write("membership", combo.getSelectedItem()));
		addRow("Membership", combo);
	}

	private void addHiddenRow(String value)
	{
		JTextField field = new JTextField(value);
		field.setToolTipText("Comma-separated item names");
		Runnable commit = () -> write("hiddenItems", field.getText().trim());
		field.addActionListener(e -> commit.run());
		field.addFocusListener(new FocusAdapter()
		{
			@Override
			public void focusLost(FocusEvent e)
			{
				commit.run();
			}
		});
		addRow("Hidden items", field);
	}

	private void addRow(String label, JComponent control)
	{
		JLabel text = new JLabel(label);
		text.setFont(FontManager.getRunescapeSmallFont());
		text.setForeground(ColorScheme.LIGHT_GRAY_COLOR);

		GridBagConstraints c = new GridBagConstraints();
		c.gridy = row++;
		c.insets = new Insets(1, 0, 1, 4);
		c.anchor = GridBagConstraints.WEST;
		c.gridx = 0;
		c.weightx = 0;
		body.add(text, c);

		c.gridx = 1;
		c.weightx = 1;
		c.fill = GridBagConstraints.HORIZONTAL;
		c.insets = new Insets(1, 0, 1, 0);
		body.add(control, c);
	}

	private void write(String key, Object value)
	{
		executor.execute(() -> configManager.setConfiguration(MerchConfig.GROUP, key, value));
	}
}
