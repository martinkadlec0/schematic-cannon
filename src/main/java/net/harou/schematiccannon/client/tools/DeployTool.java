package net.harou.schematiccannon.client.tools;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.vertex.PoseStack;

import net.harou.schematiccannon.client.ModKeys;
import net.harou.schematiccannon.client.SchematicTransformation;
import net.harou.schematiccannon.client.gui.Icons;
import net.harou.schematiccannon.client.render.ModBufferSource;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

public class DeployTool extends BuiltInTool {

	public DeployTool() {
		super("deploy", Icons.I_TOOL_DEPLOY);
	}

	@Override
	public void init() {
		super.init();
		selectionRange = -1;
	}

	@Override
	public void updateSelection() {
		if (schematicHandler.isActive() && selectionRange == -1) {
			selectionRange = (int) (schematicHandler.getBounds()
				.getCenter()
				.length() / 2);
			selectionRange = Mth.clamp(selectionRange, 1, 100);
		}
		selectIgnoreBlocks = ModKeys.sprintKeyDown();
		super.updateSelection();
	}

	@Override
	public void renderTool(PoseStack ms, ModBufferSource buffer, Vec3 camera, float pt) {
		super.renderTool(ms, buffer, camera, pt);

		if (selectedPos == null)
			return;

		// The schematic's bounds where a right click would deploy it, turned and flipped like the schematic
		Vec3 pos = lastChasingSelectedPos.lerp(chasingSelectedPos, pt);
		Vec3 center = schematicHandler.getBounds()
			.getCenter();
		ms.pushPose();
		ms.translate(pos.x - (int) center.x - camera.x, pos.y - camera.y, pos.z - (int) center.z - camera.z);
		schematicHandler.getTransformation()
			.applyTurn(ms, pt);
		schematicHandler.renderOutline(ms, buffer, schematicHandler.getPreviewOutlineColor(), false, null, pt);
		ms.popPose();
	}

	@Override
	public boolean handleMouseWheel(int delta) {
		if (!selectIgnoreBlocks)
			return super.handleMouseWheel(delta);
		selectionRange += delta;
		selectionRange = Mth.clamp(selectionRange, 1, 100);
		return true;
	}

	/**
	 * Where a right click would deploy the schematic, see {@link SchematicTransformation#startAt}, or null if nothing is
	 * targeted.
	 */
	@Nullable
	public BlockPos getDeployTarget() {
		if (selectedPos == null)
			return null;
		Vec3 center = schematicHandler.getBounds()
			.getCenter();
		return selectedPos.offset(-((int) center.x), 0, -((int) center.z));
	}

	@Override
	public boolean handleRightClick() {
		BlockPos target = getDeployTarget();
		if (target == null)
			return super.handleRightClick();

		schematicHandler.getTransformation()
			.startAt(target);
		schematicHandler.deploy();
		return true;
	}

}
