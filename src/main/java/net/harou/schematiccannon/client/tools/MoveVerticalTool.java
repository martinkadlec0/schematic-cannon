package net.harou.schematiccannon.client.tools;

import net.harou.schematiccannon.client.gui.Icons;

public class MoveVerticalTool extends BuiltInTool {

	public MoveVerticalTool() {
		super("move_y", Icons.I_TOOL_MOVE_Y);
	}

	@Override
	public boolean handleMouseWheel(int delta) {
		if (schematicHandler.isDeployed()) {
			schematicHandler.getTransformation()
				.move(0, delta, 0);
			schematicHandler.markDirty();
		}
		return true;
	}

}
