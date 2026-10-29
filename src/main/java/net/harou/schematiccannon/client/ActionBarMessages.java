package net.harou.schematiccannon.client;

import java.util.Objects;

import org.jetbrains.annotations.Nullable;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * What the held schematic says in the action bar. One message is shown, the first of: a recent tool message, the
 * download's progress or failure, the placement problem.
 */
class ActionBarMessages {

	/** The action bar fades after a few seconds, so a lasting message (e.g. a placement problem) is shown again this often */
	private static final int REFRESH_TICKS = 40;
	/** How long a message about something that happened (a tool's message, a failed download) is shown */
	static final int EVENT_TICKS = 40;

	/** Shown before anything else as it lasts only briefly; kept when another schematic is shown */
	@Nullable
	private Component toolMessage;
	private int toolMessageTicks;
	/** The download's progress or failure, shown before placement problems */
	@Nullable
	private Component downloadMessage;
	private int downloadMessageTicks;
	/** What the action bar shows, null if nothing of the schematic */
	@Nullable
	private Component shownMessage;
	private int shownMessageTicks;

	/**
	 * Shows a tool's message for a while, e.g. a value the player just changed with it.
	 */
	void showToolMessage(Component message) {
		toolMessage = message;
		toolMessageTicks = EVENT_TICKS;
	}

	void showDownloadMessage(Component message, int ticks) {
		downloadMessage = message;
		downloadMessageTicks = ticks;
	}

	void clearDownloadMessage() {
		downloadMessage = null;
	}

	/**
	 * Called when a schematic is shown: its message is shown even if it reads the same as the one before, and a
	 * download message was about the schematic shown before.
	 */
	void onSchematicShown() {
		shownMessage = null;
		downloadMessage = null;
		downloadMessageTicks = 0;
	}

	/**
	 * @param problem why the schematic may not be placed where the player is placing it, if so
	 */
	void tick(@Nullable Component problem) {
		if (downloadMessageTicks > 0 && --downloadMessageTicks == 0)
			downloadMessage = null;
		if (toolMessageTicks > 0 && --toolMessageTicks == 0)
			toolMessage = null;
		Component message = toolMessage != null ? toolMessage
			: downloadMessage != null ? downloadMessage
			: problem != null ? problem.copy()
				.withStyle(ChatFormatting.RED) : null;

		Hud hud = Minecraft.getInstance().gui.hud;
		if (Objects.equals(message, shownMessage)) {
			if (message != null && ++shownMessageTicks >= REFRESH_TICKS) {
				shownMessageTicks = 0;
				hud.setOverlayMessage(message, false);
			}
			return;
		}
		if (message != null)
			hud.setOverlayMessage(message, false);
		else if (shownMessage != null)
			hud.setOverlayMessage(CommonComponents.EMPTY, false);
		shownMessage = message;
		shownMessageTicks = 0;
	}

}
