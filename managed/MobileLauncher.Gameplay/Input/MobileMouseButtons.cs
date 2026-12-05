using System;
using Microsoft.Xna.Framework.Input;
using MonoMod.RuntimeDetour;
using Terraria;
using Terraria.GameInput;

namespace MobileJoystick;

internal static class MobileMouseButtons
{
	[Flags]
	internal enum Buttons { None = 0, Left = 1, Right = 2, Middle = 4 }

	private static Buttons active, previous;
	private static Buttons heldControlButtons;
	private static bool maskTouchLeft;

	internal static IDisposable Install()
		=> new Hook(typeof(Mouse).GetMethod(nameof(Mouse.GetState), Type.EmptyTypes),
			(Func<Func<MouseState>, MouseState>)ReadMouse);

	internal static void BeginFrame() { previous = active; active = Buttons.None; maskTouchLeft = false; }
	internal static void Reset() { active = previous = heldControlButtons = Buttons.None; maskTouchLeft = false; }

	private static MouseState ReadMouse(Func<MouseState> original) => Merge(original(), active);

	internal static MouseState Merge(MouseState state, Buttons buttons)
	{
		if (buttons == Buttons.None && !maskTouchLeft) return state;
		return new MouseState(state.X, state.Y, state.ScrollWheelValue,
			(buttons & Buttons.Left) != 0 ? ButtonState.Pressed
				: maskTouchLeft ? ButtonState.Released : state.LeftButton,
			(buttons & Buttons.Middle) != 0 ? ButtonState.Pressed : state.MiddleButton,
			(buttons & Buttons.Right) != 0 ? ButtonState.Pressed : state.RightButton,
			state.XButton1, state.XButton2);
	}

	internal static void Apply(bool middle, bool both)
	{
		// Once the two fingers form a chord, keep each mouse button down until its own finger lifts.
		if (MobileWorldInteraction.ControlMouseChord) heldControlButtons = Buttons.Left | Buttons.Right;
		else if (heldControlButtons != Buttons.None) {
			bool left = MobileWorldInteraction.LeftControlHeld && PlayerInput.Triggers.Current.MouseLeft;
			heldControlButtons = (left ? Buttons.Left : Buttons.None)
				| (MobileWorldInteraction.RightControlHeld ? Buttons.Right : Buttons.None);
		}
		active = heldControlButtons | (middle ? Buttons.Middle : Buttons.None) | (both ? Buttons.Left | Buttons.Right : Buttons.None);
		// SDL can keep reporting its primary touch as a left click while another HUD finger remains.
		maskTouchLeft = MobileTrackpad.EmulatesTouchMouse && MobileJoystickInput.CanUseWorldItem
			&& (MobileJoystickInput.HasAnyControlTouch || previous != Buttons.None)
			&& !PlayerInput.Triggers.Current.MouseLeft;
		if ((active | previous) == Buttons.None && !maskTouchLeft) return;
		PlayerInput.MouseInfo = Merge(PlayerInput.MouseInfo, active);
		if (((active | previous) & Buttons.Left) != 0)
			MergeTrigger("MouseLeft", "Mouse1", Buttons.Left, ref Main.mouseLeft, ref Main.mouseLeftRelease);
		if (((active | previous) & Buttons.Right) != 0)
			MergeTrigger("MouseRight", "Mouse2", Buttons.Right, ref Main.mouseRight, ref Main.mouseRightRelease);
		if (((active | previous) & Buttons.Middle) != 0)
			MergeTrigger("MouseMiddle", "Mouse3", Buttons.Middle, ref Main.mouseMiddle, ref Main.mouseMiddleRelease);
	}

	private static void MergeTrigger(string key, string mouseKey, Buttons button, ref bool mouseDown, ref bool release)
	{
		var triggers = PlayerInput.Triggers;
		bool synthetic = (active & button) != 0;
		bool down = synthetic || triggers.Current.KeyStatus[key];
		bool wasDown = (previous & button) != 0 || triggers.Old.KeyStatus[key];
		triggers.Current.KeyStatus[key] = mouseDown = down;
		triggers.JustPressed.KeyStatus[key] = down && !wasDown;
		triggers.JustReleased.KeyStatus[key] = !down && wasDown;
		if (synthetic) {
			release = !wasDown;
			if (!PlayerInput.MouseKeys.Contains(mouseKey)) PlayerInput.MouseKeys.Add(mouseKey);
			if (PlayerInput.CurrentProfile != null) {
				foreach (string binding in LauncherControlBindings.Resolve(mouseKey, PlayerInput.CurrentProfile.InputModes[InputMode.Keyboard].KeyStatus))
					if (binding.Contains('/')) MobileModKeybinds.Hold(binding);
			}
		} else if (!down) release = true;
	}
}
