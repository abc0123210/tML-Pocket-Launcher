using System;
using System.Collections.Generic;
using System.Runtime.CompilerServices;
using Microsoft.Xna.Framework;
using MonoMod.RuntimeDetour;
using Terraria;
using Terraria.GameInput;

namespace MobileJoystick;

internal static class MobileTargetLock
{
	private static NPC target;
	private static MobileTargetLockPriority previousPriority;
	private static Vector2? cursorScreen;
	private static bool ownsNativeLock;

	internal static IDisposable Install() => new Hook(typeof(LockOnHelper).GetMethod(nameof(LockOnHelper.Update)), (Action<Action>)Update);

	// SDL can report the finger pressing the lock button as the primary mouse.
	// Keep the last world pointer in screen space so camera movement and zoom still apply.
	internal static void ObserveWorldTouch(Vector2 screen) => cursorScreen = screen;

	internal static void SampleCursor()
	{
		if (Main.dedServ || Main.gameMenu || !Main.hasFocus || Main.playerInventory || Main.mapFullscreen) return;
		if (MobileTouchInput.UsingKeyboardMouse || !MobileTouchInput.UsingTouch && !MobileTrackpad.Enabled && !MobileJoystickInput.HasAnyControlTouch) {
			var mouse = PlayerInput.MouseInfo;
			cursorScreen = new Vector2(mouse.X, mouse.Y) * PlayerInput.RawMouseScale;
			return;
		}
		if (!MobileJoystickInput.CanUseWorldItem) return;
		if (MobileJoystickInput.AimOnlyWorld) cursorScreen = MobileJoystickInput.AimOnlyCursor;
		else if (MobileWorldInteraction.DirectUseHeld) cursorScreen = MobileWorldInteraction.PrecisionPosition;
		else if (MobileJoystickInput.HasTouchAimPosition) cursorScreen = MobileJoystickInput.TouchAimPosition;
		else if (MobileTrackpad.Enabled) cursorScreen = MobileTrackpad.ScreenPosition;
	}

	internal static void Release()
	{
		target = null;
		Suspend();
	}

	internal static void Suspend()
	{
		if (!ownsNativeLock) return;
		ownsNativeLock = false;
		LockOnHelper.ForceUsability = false;
		SetActive(null, false);
		CanLockOn(null) = false;
	}

	internal static void Reset()
	{
		Release();
		cursorScreen = null;
	}

	private static void Update(Action original)
	{
		if (!MobileJoystickInput.TargetLockEnabled || !MobileJoystickInput.EnabledThisFrame || Main.mapFullscreen || PlayerInput.UsingGamepad) {
			Suspend();
			original();
			return;
		}

		var priority = MobileJoystickConfig.Instance.TargetLockPriority;
		bool pinned = priority == MobileTargetLockPriority.NearCursor && previousPriority == priority
			&& target is { active: true, life: > 0 } && ReferenceEquals(target, Main.npc[target.whoAmI]);
		previousPriority = priority;
		if (!pinned) {
			Vector2 origin = Main.LocalPlayer.Center;
			if (priority == MobileTargetLockPriority.NearCursor) {
				// A first-frame HUD press can precede every world pointer sample.
				// In that case use the same logical aim the attack control will use.
				origin = MobileWorldInteraction.ToWorld(cursorScreen ?? MobileJoystickPlayer.GetTouchAimPointer());
			}
			// Use vanilla's 2000-pixel search, player-relative bounds, lighting and enemy filters.
			RefreshTargets(null, origin, 2000f);
			float closest = float.PositiveInfinity;
			target = null;
			foreach (int slot in Targets(null)) {
				NPC candidate = Main.npc[slot];
				float distance = Vector2.DistanceSquared(origin, candidate.Center);
				if (distance >= closest) continue;
				closest = distance;
				target = candidate;
			}
		}

		// Native prediction, line-of-sight checks, item use and the rotating marker all read this list.
		// FocusTarget leaves the supplied target alone while Update evaluates those checks.
		List<int> targets = Targets(null);
		targets.Clear();
		if (target != null) targets.Add(target.whoAmI);
		PickedTarget(null) = target == null ? -1 : 0;
		Enabled(null) = target != null;
		ownsNativeLock = LockOnHelper.ForceUsability = true;
		var savedMode = LockOnHelper.UseMode;
		LockOnHelper.UseMode = LockOnHelper.LockOnMode.FocusTarget;
		try { original(); }
		finally { LockOnHelper.UseMode = savedMode; }
	}

	[UnsafeAccessor(UnsafeAccessorKind.StaticMethod, Name = "RefreshTargets")]
	private static extern void RefreshTargets(LockOnHelper owner, Vector2 position, float radius);
	[UnsafeAccessor(UnsafeAccessorKind.StaticMethod, Name = "SetActive")]
	private static extern void SetActive(LockOnHelper owner, bool on);
	[UnsafeAccessor(UnsafeAccessorKind.StaticField, Name = "_targets")]
	private static extern ref List<int> Targets(LockOnHelper owner);
	[UnsafeAccessor(UnsafeAccessorKind.StaticField, Name = "_pickedTarget")]
	private static extern ref int PickedTarget(LockOnHelper owner);
	[UnsafeAccessor(UnsafeAccessorKind.StaticField, Name = "_enabled")]
	private static extern ref bool Enabled(LockOnHelper owner);
	[UnsafeAccessor(UnsafeAccessorKind.StaticField, Name = "_canLockOn")]
	private static extern ref bool CanLockOn(LockOnHelper owner);
}
