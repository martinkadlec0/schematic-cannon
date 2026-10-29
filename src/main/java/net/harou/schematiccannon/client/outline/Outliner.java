package net.harou.schematiccannon.client.outline;

import java.util.HashMap;
import java.util.Map;

import com.mojang.blaze3d.vertex.PoseStack;

import net.harou.schematiccannon.client.outline.Outline.OutlineParams;
import net.harou.schematiccannon.client.render.ModBufferSource;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Keeps short-lived outlines alive while they are refreshed every tick and fades them out afterwards.
 */
public class Outliner {

	private static final Outliner INSTANCE = new Outliner();

	private final Map<Object, OutlineEntry> outlines = new HashMap<>();

	public static Outliner getInstance() {
		return INSTANCE;
	}

	public OutlineParams chaseAABB(Object slot, AABB bb) {
		OutlineEntry entry = outlines.computeIfAbsent(slot, $ -> new OutlineEntry(new ChasingAABBOutline(bb)));
		entry.ticksTillRemoval = 1;
		entry.outline.target(bb);
		return entry.outline.getParams();
	}

	public void clear() {
		outlines.clear();
	}

	public void tickOutlines() {
		outlines.values()
			.removeIf(entry -> {
				entry.tick();
				return !entry.isAlive();
			});
	}

	public void renderOutlines(PoseStack ms, ModBufferSource buffer, Vec3 camera, float pt) {
		outlines.forEach((key, entry) -> {
			ChasingAABBOutline outline = entry.outline;
			OutlineParams params = outline.getParams();
			params.alpha = 1;
			if (entry.isFading()) {
				int prevTicks = entry.ticksTillRemoval + 1;
				float fadeticks = OutlineEntry.FADE_TICKS;
				float lastAlpha = prevTicks >= 0 ? 1 : 1 + (prevTicks / fadeticks);
				float currentAlpha = 1 + (entry.ticksTillRemoval / fadeticks);
				float alpha = Mth.lerp(pt, lastAlpha, currentAlpha);

				params.alpha = alpha * alpha * alpha;
				if (params.alpha < 1 / 8f)
					return;
			}
			outline.render(ms, buffer, camera, pt);
		});
	}

	private static class OutlineEntry {
		static final int FADE_TICKS = 8;

		final ChasingAABBOutline outline;
		int ticksTillRemoval = 1;

		OutlineEntry(ChasingAABBOutline outline) {
			this.outline = outline;
		}

		boolean isAlive() {
			return ticksTillRemoval >= -FADE_TICKS;
		}

		boolean isFading() {
			return ticksTillRemoval < 0;
		}

		void tick() {
			ticksTillRemoval--;
			outline.tick();
		}
	}

}
