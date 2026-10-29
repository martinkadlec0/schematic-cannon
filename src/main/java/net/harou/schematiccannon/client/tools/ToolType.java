package net.harou.schematiccannon.client.tools;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.harou.schematiccannon.client.ClientSchematicTools;
import net.minecraft.world.item.ItemStack;

/**
 * The built-in tools of the schematic tool bar.
 */
public final class ToolType {

	public static final SchematicToolBase DEPLOY = new DeployTool();
	public static final SchematicToolBase MOVE = new MoveTool();
	public static final SchematicToolBase MOVE_Y = new MoveVerticalTool();
	public static final SchematicToolBase ROTATE = new RotateTool();
	public static final SchematicToolBase FLIP = new FlipTool();
	public static final SchematicToolBase PRINT = new PlaceTool();

	/**
	 * The tools for a deployed schematic: the ones registered for its source (see {@link ClientSchematicTools}) first,
	 * then the built-in ones. {@link #MOVE} is the one selected after deploying.
	 */
	public static List<SchematicToolBase> getTools(ItemStack stack, boolean creative) {
		List<SchematicToolBase> tools = new ArrayList<>(ClientSchematicTools.get(stack));
		Collections.addAll(tools, MOVE, MOVE_Y, DEPLOY, ROTATE, FLIP);
		if (creative)
			tools.add(PRINT);
		return tools;
	}

	private ToolType() {
	}

}
