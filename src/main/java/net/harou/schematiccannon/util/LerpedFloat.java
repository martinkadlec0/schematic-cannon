package net.harou.schematiccannon.util;

import net.minecraft.util.Mth;

/**
 * A value that closes in on its target every tick, interpolated between ticks for rendering.
 */
public class LerpedFloat {

	/** The part of the remaining way to the target the value covers each tick */
	private static final float SPEED = 0.45f;

	private final boolean angular;
	private float previousValue;
	private float value;
	private float chaseTarget;

	private LerpedFloat(boolean angular) {
		this.angular = angular;
	}

	public static LerpedFloat linear() {
		return new LerpedFloat(false);
	}

	/**
	 * For an angle in degrees, which takes the shorter way around to its target.
	 */
	public static LerpedFloat angular() {
		return new LerpedFloat(true);
	}

	/**
	 * Sets the value and its target, without animating.
	 */
	public void startWithValue(float value) {
		previousValue = this.value = chaseTarget = value;
	}

	/**
	 * Jumps to the chase target without animating.
	 */
	public void snapToTarget() {
		previousValue = value = chaseTarget;
	}

	public void updateChaseTarget(float target) {
		chaseTarget = angular ? value + Mth.wrapDegrees(target - value) : target;
	}

	public void tickChaser() {
		previousValue = value;
		value = Mth.equal(value, chaseTarget) ? chaseTarget : value + (chaseTarget - value) * SPEED;
	}

	public float getValue(float partialTicks) {
		return angular ? Mth.rotLerp(partialTicks, previousValue, value)
			: Mth.lerp(partialTicks, previousValue, value);
	}

	public float getChaseTarget() {
		return chaseTarget;
	}

}
