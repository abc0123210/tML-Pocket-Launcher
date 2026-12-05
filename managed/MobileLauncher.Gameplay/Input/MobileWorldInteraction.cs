using System;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Input.Touch;
using Terraria;
using Terraria.GameInput;
using Terraria.ID;
using Terraria.ModLoader;

namespace MobileJoystick;

// Touch owns the gesture; Terraria owns the interaction and its networking.
internal static partial class MobileWorldInteraction
{
	private const int NoContact = int.MinValue;
	private static int contactId = NoContact;
	private static Vector2 target;
	private static bool tilePending, syntheticWasDown, rightDown, rightPressed;
	private static bool directToolPress, directToolStarted, rightOnlyContact, worldAltUse, suppressTouchMouseTail;
	private static bool stickRightWasDown, suppressStickLeft;
	private static int aimOnlyFinger = NoContact;
	private static bool aimOnlyTouchHeld;
	private static bool DirectRight => rightOnlyContact && OwnsWorldPress || MobileInventorySystem.WorldRightUseHeld;
	private static bool GuardLeft => DirectRight || suppressTouchMouseTail || suppressStickLeft || machinePressHandled || MobileExternalUiSystem.BlocksWorldClickThrough;

	private static void SuppressLeftTrigger()
	{
		Main.mouseLeft = PlayerInput.Triggers.Current.MouseLeft = false;
		PlayerInput.Triggers.JustPressed.MouseLeft = false;
	}

	internal static void BeforeItemCheck(Player player)
	{
		if (player.whoAmI != Main.myPlayer || !GuardLeft
			|| MobileJoystickInput.IsActionDown(MobileControlAction.MouseLeftAndRight)) return;
		SuppressLeftTrigger();
		// Vanilla resolves right-click before ItemCheck and may already have armed an alternate use.
		if (player.altFunctionUse == 0) player.controlUseItem = false;
	}
	private static double toolPressStart;
	private static long nextRightRepeat;
	private static bool RepeatRightPress(bool held, bool initial)
	{
		if (!held) { nextRightRepeat = 0; return false; }
		long now = Environment.TickCount64;
		if (initial || nextRightRepeat == 0) { nextRightRepeat = now + 320; return false; }
		if (now < nextRightRepeat) return false;
		nextRightRepeat = now + 120;
		return true;
	}
	internal static bool DirectUseHeld => OwnsWorldPress && directToolPress;
	internal static bool PrecisionHeld => DirectUseHeld && IsPrecisionItem(Main.LocalPlayer.HeldItem);
	internal static Vector2 PrecisionPosition => target;
	internal static bool ShowMagnifier => PrecisionHeld && MobilePrecisionMagnifier.IsLongPress(toolPressStart,
		System.Diagnostics.Stopwatch.GetTimestamp() / (double)System.Diagnostics.Stopwatch.Frequency);
	internal static bool IsWorldChest(Point tile)
	{
		if (!WorldGen.InWorld(tile.X, tile.Y, 10)) return false;
		Tile t = Main.tile[tile.X, tile.Y];
		return t.HasTile && (TileID.Sets.BasicChest[t.TileType] || IsCalamityBatteryMachine(t.TileType));
	}

	internal static bool IsPrecisionItem(Item item) => item is { IsAir: false }
		&& (item.createTile > -1 || item.createWall > 0 || item.pick > 0 || item.axe > 0 || item.hammer > 0);
	private static bool rawLeft, rawRight, rawLeftPressed, rawLeftReleased;
	internal static bool OwnsWorldPress => contactId != NoContact;
	internal static bool UsesRightTrigger => rightDown;
	internal static bool LeftControlHeld { get; private set; }
	internal static bool RightControlHeld => rightDown && !OwnsWorldPress && !MobileInventorySystem.WorldUseHeld;
	internal static bool ControlMouseChord => LeftControlHeld && RightControlHeld && !GuardLeft;

	internal static void Reset()
	{
		nextRightRepeat = 0;
		MobileInteractionTarget.Reset();
		contactId = NoContact;
		machineFinger = aimOnlyFinger = NoContact;
		aimOnlyTouchHeld = false;
		machinePressHandled = trackpadDown = false;
		rightOnlyContact = worldAltUse = directToolPress = directToolStarted = suppressTouchMouseTail = false;
		stickRightWasDown = suppressStickLeft = false;
		tilePending = LeftControlHeld = rightDown = rightPressed = false;
		if (syntheticWasDown && !rawRight) {
			Main.mouseRight = false;
			Main.mouseRightRelease = true;
			PlayerInput.Triggers.Current.MouseRight = false;
			PlayerInput.Triggers.JustPressed.MouseRight = false;
		}
		syntheticWasDown = false;
	}

	internal static void UpdateInput()
	{
		rawLeft = PlayerInput.Triggers.Current.MouseLeft;
		rawRight = Main.hasFocus && PlayerInput.Triggers.Current.MouseRight;
		rawLeftPressed = PlayerInput.Triggers.JustPressed.MouseLeft;
		rawLeftReleased = PlayerInput.Triggers.JustReleased.MouseLeft;
		bool wasDown = syntheticWasDown;
		directToolStarted = false;
		LeftControlHeld = rightDown = rightPressed = false;
		bool mobileBag = MobileJoystickInput.InventoryGameplayControls;
		if (!MobileJoystickInput.CanUseWorldItem || MobileJoystickInput.WasActionPressed(MobileControlAction.Inventory)) {
			Reset();
			return;
		}

		bool aimOnly = MobileJoystickInput.AimOnlyWorld;
		machinePressHandled = !aimOnly && UpdateBatteryMachinePress();
		if (aimOnly) {
			machineFinger = contactId = NoContact;
			tilePending = directToolPress = rightOnlyContact = worldAltUse = false;
			bool heldAimFinger = false;
			foreach (var touch in MobileJoystickInput.ActiveContacts) {
				if (touch.Id == aimOnlyFinger) heldAimFinger |= !touch.IsReleased;
				if (touch.State != TouchLocationState.Pressed || MobileJoystickInput.ContactBelongsToControl(touch)
					|| MobileInventorySystem.OwnsContact(touch.Id) || MobileInventorySystem.BlocksControl(touch.Position)
					|| MobileChatSystem.BlocksControl(touch.Position) || OverUi(touch.Position)) continue;
				MobileJoystickInput.ParkAimOnlyCursor(touch.Position);
				aimOnlyFinger = touch.Id;
				heldAimFinger = true;
				break;
			}
			if (!heldAimFinger) aimOnlyFinger = NoContact;
			aimOnlyTouchHeld = heldAimFinger || MobileJoystickInput.AimOnlyStickHeld;
			if (!MobileJoystickInput.HasExternalUiTouch) {
				Vector2 cursor = MobileJoystickInput.AimOnlyCursor;
				MobileJoystickInput.ParkAimOnlyCursor(cursor);
				SetPointer(cursor);
			}
		}
		else { aimOnlyFinger = NoContact; aimOnlyTouchHeld = false; }
		if (machinePressHandled) {
			contactId = NoContact;
			tilePending = directToolPress = rightDown = syntheticWasDown = false;
			SuppressLeftTrigger();
			Main.mouseRight = PlayerInput.Triggers.Current.MouseRight = false;
			PlayerInput.Triggers.JustPressed.MouseRight = false;
			return;
		}

		// Inventory owns direct world presses while its panels are open.
		if (mobileBag) contactId = NoContact;
		bool found = false;
		foreach (MobileTouchContact contact in MobileJoystickInput.ActiveContacts) {
			if (contact.Id != contactId) continue;
			found = !contact.IsReleased;
			if (found && directToolPress) target = contact.Position;
			break;
		}
		// SDL may still report its emulated left button on the touch release sample.
		suppressTouchMouseTail = !mobileBag && !found && rawLeft && (rightOnlyContact || suppressTouchMouseTail);
		if (!found) { contactId = NoContact; tilePending = rightOnlyContact = worldAltUse = directToolPress = false; }

		bool startedContact = false;
		if (!aimOnly && !mobileBag && !MobileTrackpad.Enabled && contactId == NoContact) foreach (MobileTouchContact contact in MobileJoystickInput.ActiveContacts) {
			if (contact.State != TouchLocationState.Pressed || MobileJoystickInput.ContactBelongsToControl(contact)
				|| contact.Position.X < 0 || contact.Position.Y < 0 || contact.Position.X >= PlayerInput.RealScreenWidth || contact.Position.Y >= PlayerInput.RealScreenHeight
				|| MobileInventorySystem.OwnsContact(contact.Id) || MobileInventorySystem.BlocksControl(contact.Position) || OverUi(contact.Position)) continue;
			MobileTargetLock.ObserveWorldTouch(contact.Position);
			Vector2 world = ToWorld(contact.Position);
			Point tile = world.ToTileCoordinates();
			bool nonTile = HasChatTarget(world) || HasProjectileTarget(world);
			bool hasTile = WorldGen.InWorld(tile.X, tile.Y, 10) && Main.tile[tile.X, tile.Y].HasTile;
			bool empty = !nonTile && !hasTile;
			rightOnlyContact = MobileJoystickInput.AimRightClickMode;
			worldAltUse = empty && rightOnlyContact;
			if (empty && !rightOnlyContact && Main.LocalPlayer.HeldItem.IsAir) continue;
			suppressTouchMouseTail = false;
			contactId = contact.Id;
			startedContact = true;
			target = contact.Position;
			tilePending = !nonTile && hasTile;
			// World use belongs to this finger, independent of the movement stick
			// and the launcher's single primary-mouse contact. Interaction targets
			// still get their existing native right-click pass first.
			directToolPress = empty && !rightOnlyContact;
			directToolStarted = directToolPress;
			toolPressStart = System.Diagnostics.Stopwatch.GetTimestamp() / (double)System.Diagnostics.Stopwatch.Frequency;
			break;
		}

		bool aimRight = MobileJoystickInput.AimRightClickHeld;
		// MouseInfo is the sampled SDL mouse before other control passes clear the trigger.
		bool sdlLeft = PlayerInput.MouseInfo.LeftButton == Microsoft.Xna.Framework.Input.ButtonState.Pressed;
		bool explicitUseButton = MobileJoystickInput.IsActionDown(MobileControlAction.UseItem);
		bool swapHasInteractTarget = Main.HasSmartInteractTarget || Main.SmartInteractShowingGenuine || Main.SmartInteractShowingFake || Main.HoveringOverAnNPC;
		bool swapUseLeft = MobileJoystickInput.IsActionDown(MobileControlAction.SwapUseInteract) && !swapHasInteractTarget;
		LeftControlHeld = MobileJoystickInput.AttackHeld && MobileJoystickInput.AimAndUseMode || explicitUseButton || swapUseLeft;
		bool otherLeft = DirectUseHeld || MobileInventorySystem.WorldLeftUseHeld || MobileJoystickInput.AimAndUseMode
			|| explicitUseButton || swapUseLeft;
		suppressStickLeft = !otherLeft && (aimRight || aimOnlyTouchHeld || stickRightWasDown || suppressStickLeft && sdlLeft);
		stickRightWasDown = aimRight;
		bool buttonRight = MobileJoystickInput.IsActionDown(MobileControlAction.Interact);
		if (MobileCalamityMechInput.HasActiveMech && !LeftControlHeld) {
			// The aim wheel uses the same repeat cadence as a held world touch.
			buttonRight &= MobileJoystickInput.WasActionPressed(MobileControlAction.Interact);
		}
		bool explicitRight = aimRight || buttonRight
			|| MobileJoystickInput.IsActionDown(MobileControlAction.SmartInteract)
			|| (MobileJoystickInput.IsActionDown(MobileControlAction.SwapUseInteract) && swapHasInteractTarget);
		if (DirectUseHeld) SetPointer(target);
		bool bagRight = mobileBag && MobileInventorySystem.WorldRightUseHeld;
		rightDown = bagRight || OwnsWorldPress && !directToolPress || (!DirectUseHeld && !MobileInventorySystem.WorldUseHeld
			&& explicitRight && (mobileBag || !MobileInventorySystem.BlocksWorldUse));
		rightPressed = rightDown && (!wasDown || startedContact || aimRight && MobileJoystickInput.AttackJustPressed
			|| bagRight && MobileInventorySystem.WorldRightUseStarted);
        bool repeat = RepeatRightPress(rightDown && !ControlMouseChord && !mobileBag && (aimRight || rightOnlyContact && OwnsWorldPress), rightPressed);
        if (repeat) {
            rightPressed = true;
            if (rightOnlyContact && OwnsWorldPress) {
                Point tile = ToWorld(target).ToTileCoordinates();
                tilePending = WorldGen.InWorld(tile.X, tile.Y, 10) && Main.tile[tile.X, tile.Y].HasTile;
            }
        }
		if (suppressTouchMouseTail || suppressStickLeft) SuppressLeftTrigger();
		if (rightDown) {
			if (bagRight) SetPointer(MobileInventorySystem.WorldUsePosition);
			else if (OwnsWorldPress) SetPointer(target);
			else if (MobileJoystickInput.AimRightClickHeld) MobileJoystickPlayer.ApplyTouchAim();
			else if (MobileJoystickInput.HasTouchAimPosition) SetPointer(MobileJoystickInput.TouchAimPosition);
			else if (Main.HasSmartInteractTarget && Main.SmartInteractNPC >= 0)
				SetPointer(ToScreen(Main.npc[Main.SmartInteractNPC].Center));
			else if (Main.HasSmartInteractTarget && Main.SmartInteractX >= 0)
				SetPointer(ToScreen(new Vector2(Main.SmartInteractX * 16 + 8, Main.SmartInteractY * 16 + 8)));
			else SetPointer(ToScreen(Main.LocalPlayer.Center + new Vector2(Main.LocalPlayer.direction * 80, 0)));
			Main.mouseRight = PlayerInput.Triggers.Current.MouseRight = true;
			Main.mouseRightRelease = rightPressed || rawRight && Main.mouseRightRelease;
			PlayerInput.Triggers.JustPressed.MouseRight |= rightPressed;
			PlayerInput.Triggers.JustReleased.MouseRight = false;
			if (rightPressed) Main.npcChatRelease = true;
			Main.mouseLeft = PlayerInput.Triggers.Current.MouseLeft = false;
			PlayerInput.Triggers.JustPressed.MouseLeft = false;
		}
		else if (wasDown && !rawRight) {
			Main.mouseRight = false;
			Main.mouseRightRelease = true;
			PlayerInput.Triggers.Current.MouseRight = false;
			PlayerInput.Triggers.JustPressed.MouseRight = false;
			PlayerInput.Triggers.JustReleased.MouseRight = true;
		}
		syntheticWasDown = rightDown;
	}

	internal static void SetControls(Player player)
	{
		if (machinePressHandled) {
			player.controlUseTile = player.controlUseItem = false;
			SuppressLeftTrigger();
			return;
		}
		if (DirectUseHeld) {
			SetPointer(target);
			Main.SmartCursorWanted_Mouse = player.controlSmart = false;
			player.controlUseTile = false;
			player.controlUseItem = true;
			if (directToolStarted) {
				player.delayUseItem = false;
				player.releaseUseItem = true;
			}
			player.mouseInterface = false;
			Main.blockMouse = false;
			return;
		}
		if (GuardLeft) {
			SuppressLeftTrigger();
			player.controlUseItem = false;
		}
		if (!rightDown) return;
		// Native mouse snapshots can be restored between input polling and SetControls.
		if (MobileInventorySystem.WorldRightUseHeld) SetPointer(MobileInventorySystem.WorldUsePosition);
		else if (OwnsWorldPress) SetPointer(target);
		else if (!OwnsWorldPress) {
			if (MobileJoystickInput.AimRightClickHeld) MobileJoystickPlayer.ApplyTouchAim();
			else if (MobileJoystickInput.HasTouchAimPosition) SetPointer(MobileJoystickInput.TouchAimPosition);
		}
		// The two touch owners remain independent when the weapon button joins the aim stick.
		player.controlUseItem = ControlMouseChord;
		player.controlUseTile = !OwnsWorldPress || tilePending || worldAltUse;
		if (DirectRight) SuppressLeftTrigger();
		if (rightPressed) {
			player.releaseUseTile = true;
			if (!ControlMouseChord && (DirectRight || MobileJoystickInput.AimRightClickHeld)) player.releaseUseItem = true;
		}
		player.mouseInterface = false;
		Main.blockMouse = false;
	}

	internal static void LookForInteractions(On_Player.orig_LookForTileInteractions orig, Player player)
	{
		if (player.whoAmI == Main.myPlayer && MobileInventorySystem.WorldChestHeld) {
			LookForInventoryChest(orig, player);
			return;
		}
		bool directTile = tilePending && OwnsWorldPress;
		bool aimed = MobileInteractionTarget.HasAim;
		if (player.whoAmI != Main.myPlayer || !directTile && !aimed) { orig(player); return; }
		// A direct screen tap must not select a neighbouring smart-cursor object.
		bool smart = Main.SmartInteractShowingGenuine;
		bool inventoryOpen = Main.playerInventory;
		bool fancyOpen = Main.inFancyUI;
		var ui = Main.InGameUI.CurrentState;
		// SmartCursorLookup has already selected the mining/placement target.
		// Hover and right-click lookup use the logical crosshair temporarily;
		// ItemCheck must still receive the native smart-cursor target afterwards.
		Point toolTarget = new(Player.tileTargetX, Player.tileTargetY);
		Main.SmartInteractShowingGenuine = false;
		Vector2 pointer = MobileInventorySystem.WorldRightUseHeld ? MobileInventorySystem.WorldUsePosition
			: OwnsWorldPress ? target : rightDown && !MobileJoystickInput.AimRightClickHeld
			? MobileJoystickInput.TouchAimPosition : MobileJoystickPlayer.GetTouchAimPointer();
		SetPointer(pointer);
		Point tile = ToWorld(pointer).ToTileCoordinates();
		Player.tileTargetX = tile.X;
		Player.tileTargetY = tile.Y;
		if (aimed) player.cursorItemIconEnabled = false;
		try {
			orig(player);
			if (aimed) MobileInteractionTarget.CaptureTile(player, tile);
		}
		finally {
			Main.SmartInteractShowingGenuine = smart;
			if (!directTile) {
				Player.tileTargetX = toolTarget.X;
				Player.tileTargetY = toolTarget.Y;
			}
		}
		if (!directTile) return;
		tilePending = false;
		// GlobalTile.RightClick has no return value. Opening UI or consuming the
		// native press also signals that its callback handled this contact.
		bool handled = player.tileInteractionHappened || !Main.mouseRightRelease
			|| Main.playerInventory != inventoryOpen || Main.inFancyUI != fancyOpen || Main.InGameUI.CurrentState != ui;
		if (handled) {
			player.controlUseItem = false;
			if (Main.playerInventory) MobileInventorySystem.OpenedFromControl();
			return;
		}
		if (rightOnlyContact) {
			// Vanilla has finished tile dispatch. Keep this same press available to the
			// later alternate-item check, even when SDL still reports left as held.
			worldAltUse = true;
			player.controlUseTile = true;
			player.controlUseItem = false;
			SuppressLeftTrigger();
			return;
		}
		// An unhandled block tap uses the held item, even when the primary
		// mouse belongs to a movement finger. Keep handled chests/doors as UI.
		if (!player.HeldItem.IsAir) directToolPress = directToolStarted = true;
		else contactId = NoContact;
		rightDown = syntheticWasDown = false;
		Main.mouseRight = PlayerInput.Triggers.Current.MouseRight = rawRight;
		PlayerInput.Triggers.JustPressed.MouseRight = false;
		Main.mouseLeft = PlayerInput.Triggers.Current.MouseLeft = rawLeft || DirectUseHeld;
		PlayerInput.Triggers.JustPressed.MouseLeft = rawLeftPressed || DirectUseHeld;
		PlayerInput.Triggers.JustReleased.MouseLeft = rawLeftReleased && !DirectUseHeld;
		player.controlUseTile = rawRight;
		player.controlUseItem = rawLeft && !player.noItems && !player.CCed;
		if (DirectUseHeld) SetControls(player);
	}

	private static void LookForInventoryChest(On_Player.orig_LookForTileInteractions orig, Player player)
	{
		// Keep one native interaction per physical press, including in multiplayer while awaiting a reply.
		bool pressed = MobileInventorySystem.TryTakeWorldChestPress(out Point tile) && IsWorldChest(tile);
		bool smart = Main.SmartInteractShowingGenuine;
		Point previous = new(Player.tileTargetX, Player.tileTargetY);
		try {
			Main.SmartInteractShowingGenuine = false;
			Player.tileTargetX = tile.X;
			Player.tileTargetY = tile.Y;
			player.controlUseItem = false;
			player.controlUseTile = player.releaseUseTile = pressed;
			orig(player);
		}
		finally {
			Main.SmartInteractShowingGenuine = smart;
			Player.tileTargetX = previous.X;
			Player.tileTargetY = previous.Y;
			player.controlUseTile = false;
		}
	}

	private static bool OverUi(Vector2 point)
	{
		// The bag hit-tests each finger. Vanilla's hover flags can still refer to a slot
		// even when the next finger starts on an uncovered tile.
		if (Main.playerInventory) {
			if (MobileChatSystem.BlocksControl(point)) return true;
			if (!MobileInventorySystem.MinimapVisible) return false;
		}
		else if (Main.blockMouse || Main.LocalPlayer.lastMouseInterface && !MobileJoystickInput.HasAnyControlTouch) return true;
		return Main.mapStyle == 1 && MobileJoystickLayout.GetMinimapBounds(MobileJoystickConfig.Instance,
			PlayerInput.RealScreenWidth, PlayerInput.RealScreenHeight).Contains(point.ToPoint());
	}

	internal static void HoverOverNpcs(On_Main.orig_HoverOverNPCs orig, Main main, Rectangle mouseRectangle)
	{
		if (!MobileInteractionTarget.HasAim) { orig(main, mouseRectangle); return; }
		// NPC hover runs later, during drawing. Native smart interaction can still
		// refer to another NPC; keep preview and right-click dispatch on the crosshair.
		Vector2 point = OwnsWorldPress && rightDown ? target : MobileJoystickInput.TouchAimPosition;
		SetPointer(point);
		Point world = ToWorld(point).ToPoint();
		bool smart = Main.SmartInteractShowingGenuine;
		Main.SmartInteractShowingGenuine = false;
		try { orig(main, new Rectangle(world.X, world.Y, 1, 1)); }
		finally { Main.SmartInteractShowingGenuine = smart; }
	}

	internal static Vector2 ToWorld(Vector2 screen)
	{
		Vector2 size = new(PlayerInput.RealScreenWidth, PlayerInput.RealScreenHeight);
		Vector2 local = size * .5f + (screen - size * .5f) / Main.GameViewMatrix.Zoom;
		if (Main.LocalPlayer.gravDir == -1) local.Y = size.Y - local.Y;
		return Main.screenPosition + local;
	}
	internal static Vector2 ToScreen(Vector2 world)
	{
		Vector2 size = new(PlayerInput.RealScreenWidth, PlayerInput.RealScreenHeight);
		Vector2 local = world - Main.screenPosition;
		if (Main.LocalPlayer.gravDir == -1) local.Y = size.Y - local.Y;
		return size * .5f + (local - size * .5f) * Main.GameViewMatrix.Zoom;
	}
	internal static void SetPointer(Vector2 screen)
	{
		PlayerInput.SetZoom_Unscaled();
		Main.mouseX = (int)screen.X;
		Main.mouseY = (int)screen.Y;
		PlayerInput.CacheMousePositionForZoom();
		PlayerInput.SetZoom_World();
	}
	private static bool HasChatTarget(Vector2 world)
	{
		foreach (NPC npc in Main.ActiveNPCs) {
			bool canChat = NPCLoader.CanChat(npc) ?? (npc.townNPC || npc.type is 105 or 106 or 123 or 354 or 376 or 579 or 453 or 589 or 685);
			if (!canChat) continue;
			Rectangle bounds = new((int)npc.Bottom.X - npc.frame.Width / 2, (int)npc.Bottom.Y - npc.frame.Height, npc.frame.Width, npc.frame.Height);
			NPCLoader.ModifyHoverBoundingBox(npc, ref bounds);
			if (bounds.Contains(world.ToPoint())) return true;
		}
		return false;
	}
	private static bool HasProjectileTarget(Vector2 world)
	{
		Player player = Main.LocalPlayer;
		Vector2 center = player.Center;
		foreach (Projectile projectile in Main.ActiveProjectiles)
			if (projectile.Hitbox.Contains(world.ToPoint()) && player.IsProjectileInteractibleAndInInteractionRange(projectile, ref center)) return true;
		return false;
	}
}
