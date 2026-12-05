using System.Collections.Generic;
using System;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Terraria;
using Terraria.GameInput;
using Terraria.GameContent;
using Terraria.ID;
using Terraria.ModLoader;
using Terraria.UI;

namespace MobileJoystick;

public partial class MobileJoystickSystem : MobileSystem
{
	private IDisposable androidBackKeyboardHook;
	private IDisposable mouseButtonsHook;
	private IDisposable targetLockHook;

	public override void Load()
	{
		if (Main.dedServ) {
			return;
		}
		MobileTouchInput.Load();
		androidBackKeyboardHook = MobileKeyboardBindings.InstallBackInput();
		mouseButtonsHook = MobileMouseButtons.Install();
		targetLockHook = MobileTargetLock.Install();
		On_Main.DoUpdate_HandleInput += MobileKeyboardBindings.HandleInput;
		On_Main.DrawCursor += DrawNativeCursor;
		On_Main.DrawThickCursor += DrawNativeCursorBorder;
		On_Main.Draw += DrawTitleCursor;
		On_Player.QuickGrapple += MobileJoystickInput.AimNativeGrapple;
		On_Player.LookForTileInteractions += MobileWorldInteraction.LookForInteractions;
		On_Player.ItemCheck += EnsureSmartCursorMiningInput;
		On_Main.HoverOverNPCs += MobileWorldInteraction.HoverOverNpcs;

	}

	public override void Unload()
	{
		MobileTouchInput.Unload();
		if (!Main.dedServ) {
			On_Main.DoUpdate_HandleInput -= MobileKeyboardBindings.HandleInput;
			androidBackKeyboardHook?.Dispose();
			mouseButtonsHook?.Dispose();
			targetLockHook?.Dispose();
			On_Main.DrawCursor -= DrawNativeCursor;
			On_Main.DrawThickCursor -= DrawNativeCursorBorder;
			On_Main.Draw -= DrawTitleCursor;
		}
		if (!Main.dedServ) On_Player.QuickGrapple -= MobileJoystickInput.AimNativeGrapple;
		if (!Main.dedServ) On_Player.LookForTileInteractions -= MobileWorldInteraction.LookForInteractions;
		if (!Main.dedServ) On_Player.ItemCheck -= EnsureSmartCursorMiningInput;
		if (!Main.dedServ) On_Main.HoverOverNPCs -= MobileWorldInteraction.HoverOverNpcs;
		MobileWorldInteraction.Reset();
		MobileJoystickInput.Reset();
		NativeControlTheme.Unload();
		UiTextureAssets.Unload();
		DefaultControlTextures.Unload();
	}

	public override void PostSetupContent()
	{
		if (!Main.dedServ) DefaultControlTextures.Load();
	}

	public override void OnWorldUnload() { MobileJoystickInput.Reset(); MobileTouchInput.Reset(); MobileInteractionHighlight.Clear(); }

	public override void PostUpdateInput()
	{
		if (!Main.hasFocus) MobileTouchInput.Reset();
		MobileJoystickInput.Update();
		if (MobileInventorySystem.Enabled)
			MobileControlsSession.Get<MobileInventorySystem>().ReadPointer();
		MobileWorldInteraction.UpdateInput();
		MobileTargetLock.SampleCursor();
		MobileJoystickInput.ApplyGameplayTriggers();
		// Apply the chord after ordinary right-click handling, which can suppress left-click.
		MobileMouseButtons.Apply(MobileJoystickInput.IsActionDown(MobileControlAction.MouseMiddle),
			MobileJoystickInput.IsActionDown(MobileControlAction.MouseLeftAndRight));
		MobileModKeybinds.Apply();
	}

	private static void EnsureSmartCursorMiningInput(On_Player.orig_ItemCheck orig, Player player)
	{
		bool mobileBag = Main.playerInventory && MobileInventorySystem.Active;
		if (player.whoAmI == Main.myPlayer && MobileJoystickInput.EnabledThisFrame
			&& MobileJoystickInput.SmartCursorToolUseHeld && !MobileWorldInteraction.DirectUseHeld
			&& !MobileJoystickPlayer.CursorUseApplied && !Main.mapFullscreen
			&& !Main.ingameOptionsWindow && !Main.inFancyUI && player.talkNPC < 0
			&& (mobileBag && MobileInventorySystem.AllowsWorldItem || !Main.playerInventory && Main.mouseItem.IsAir && !MobileInventorySystem.BlocksWorldUse)) {
			// Player.Update already enforced the UI latch. ItemCheck owns reuse while held.
			if (!player.delayUseItem) player.controlUseItem = true;
			player.mouseInterface = false;
			Main.blockMouse = false;
		}
		MobileWorldInteraction.BeforeItemCheck(player);
		orig(player);
	}

	private static bool HideNativeCursor => !PlayerInput.UsingGamepad && !MobileTouchInput.UsingKeyboardMouse && (MobileJoystickConfig.Instance?.ShowMouseCursor != true || MobileJoystickInput.AimOnlyWorld);
	private static bool drawTitleCursor;
	private static bool CanDrawNativeCursor => !HideNativeCursor && (!Main.gameMenu || drawTitleCursor);
	private static void DrawNativeCursor(On_Main.orig_DrawCursor orig, Vector2 bonus, bool smart)
	{
		if (CanDrawNativeCursor) orig(bonus, smart);
	}
	private static Vector2 DrawNativeCursorBorder(On_Main.orig_DrawThickCursor orig, bool smart)
		=> CanDrawNativeCursor ? orig(smart) : Vector2.Zero;

	private static bool ShowInventoryControls => MobileJoystickInput.InventoryGameplayControls;

	private static void DrawTitleCursor(On_Main.orig_Draw orig, Main main, GameTime time)
	{
		orig(main, time);
		if (ShowInventoryControls || MobileInventorySystem.Active && !Main.hideUI && !Main.mapFullscreen) {
			// Interface layers may stop before the inventory drag/tooltip layer.
			// Draw this HUD in the same final, physical-pixel pass as the keyboard button.
			Main.spriteBatch.Begin(SpriteSortMode.Deferred, BlendState.AlphaBlend, SamplerState.LinearClamp,
				DepthStencilState.None, RasterizerState.CullCounterClockwise);
			try {
				if (ShowInventoryControls) MobileControlsSession.Get<MobileJoystickSystem>().DrawControls(inventoryOverlay: true);
				if (MobileInventorySystem.Active)
					MobileControlsSession.Get<MobileInventorySystem>().DrawInventoryForeground();
			}
			finally { Main.spriteBatch.End(); }
		}
		MobileKeyboardButton.Draw(Main.spriteBatch);
		if (!Main.gameMenu || HideNativeCursor || PlayerInput.UsingGamepad || TextureAssets.Cursors[0]?.IsLoaded != true) return;
		Vector2 cursor = MobileTouchInput.UsingKeyboardMouse && !MobileTrackpad.Enabled
			? new Vector2(Main.mouseX, Main.mouseY)
			: MobileTrackpad.ScreenPosition;
		int oldX = Main.mouseX, oldY = Main.mouseY;
		Main.spriteBatch.Begin(SpriteSortMode.Deferred, BlendState.AlphaBlend, SamplerState.PointClamp,
			DepthStencilState.None, RasterizerState.CullCounterClockwise);
		try {
			drawTitleCursor = true;
			Main.mouseX = (int)cursor.X;
			Main.mouseY = (int)cursor.Y;
			Main.DrawCursor(Main.DrawThickCursor());
		}
		finally {
			drawTitleCursor = false;
			Main.mouseX = oldX;
			Main.mouseY = oldY;
			Main.spriteBatch.End();
		}
	}

	private static readonly string[] cachedStackStrings = new string[1000];
	private static readonly Dictionary<int, string> largeStackStrings = new();
	private LegacyGameInterfaceLayer mobileHotbarLayer;
	private LegacyGameInterfaceLayer mobileControlsLayer;

	internal static string FormatStack(int stack)
	{
		if ((uint)stack < (uint)cachedStackStrings.Length) {
			return cachedStackStrings[stack] ??= stack.ToString();
		}
		if (!largeStackStrings.TryGetValue(stack, out string text)) {
			if (largeStackStrings.Count >= 256) largeStackStrings.Clear();
			text = stack.ToString();
			largeStackStrings[stack] = text;
		}
		return text;
	}

	public override void ModifyInterfaceLayers(List<GameInterfaceLayer> layers)
	{
		if (HideNativeCursor) foreach (var layer in layers)
			if (layer.Name == "Vanilla: Cursor") layer.Active = false;
		MobileJoystickConfig config = MobileJoystickConfig.Instance;
		if (config != null && config.EnableMobileControls && !PlayerInput.UsingGamepad && !MobileJoystickInput.AutoHiddenForKeyboardMouse && (!Main.playerInventory || MobileMenuSystem.DrawingEditorHud) && !Main.gameMenu) {
			int hotbarIndex = layers.FindIndex(layer => layer.Name.Equals("Vanilla: Hotbar"));
			if (hotbarIndex != -1) {
				mobileHotbarLayer ??= new LegacyGameInterfaceLayer(
					"MobileJoystick: Mobile Hotbar",
					() => {
						DrawMobileHotbar();
						return true;
					},
					InterfaceScaleType.None);
				mobileHotbarLayer.Active = true;
				layers[hotbarIndex] = mobileHotbarLayer;
			}
		}

		int mouseTextIndex = layers.FindIndex(layer => layer.Name.Equals("Vanilla: Mouse Text"));
		// Some UI mods replace the vanilla tooltip layer. Keep the controls in
		// the interface list when that optional insertion point is absent.
		if (mouseTextIndex == -1) mouseTextIndex = layers.Count;

		mobileControlsLayer ??= new LegacyGameInterfaceLayer(
			"MobileJoystick: Mobile Touch Controls",
			() => {
				if (!ShowInventoryControls) DrawControls();
				MobilePerformanceHud.Draw(Main.spriteBatch);
				return true;
			},
			InterfaceScaleType.None);
		mobileControlsLayer.Active = true;
		layers.Insert(mouseTextIndex, mobileControlsLayer);
	}

	internal void DrawControls(bool inventoryOverlay = false)
	{
		MobileJoystickConfig config = MobileJoystickConfig.Instance;
		bool editingHud = MobileMenuSystem.DrawingEditorHud;
		bool telescope = !editingHud && StargazingTouch.ShowMoveSticks;
		if (config == null || !editingHud && (!config.EnableMobileControls || !MobileJoystickInput.EnabledThisFrame && !inventoryOverlay && !telescope)
			|| MobileMenuSystem.UsesDirectEditorTouch && !MobileMenuSystem.EditingInterfaceLayout
			|| editingHud && (Main.LocalPlayer.dead || Main.LocalPlayer.ghost || Main.LocalPlayer.talkNPC >= 0)) {
			return;
		}

		SpriteBatch spriteBatch = Main.spriteBatch;
		BeginSmoothControls(spriteBatch);
		MobileControlLayout layout = editingHud ? MobileJoystickLayout.CreateControlsLayout(config, PlayerInput.RealScreenWidth, PlayerInput.RealScreenHeight) : MobileJoystickInput.Layout;
		if (telescope) layout = MobileJoystickLayout.CreateControlsLayout(config, PlayerInput.RealScreenWidth, PlayerInput.RealScreenHeight);
		else if (inventoryOverlay && (!MobileJoystickInput.EnabledThisFrame || layout.Buttons == null))
			layout = MobileJoystickInput.CreateLayout(config);
		Color color = Color.White * config.Opacity;

        foreach (MobileControlStick stick in layout.Sticks) {
			if (stick.Role == MobileJoystickRole.Grapple) continue;
			bool moving = stick.Role == MobileJoystickRole.Move;
			if (telescope ? !moving || stick.Radius <= 0 : !MobileJoystickInput.IsStickAvailable(stick)) continue;
			bool active = telescope ? StargazingTouch.MoveStick == stick : (moving ? MobileJoystickInput.MoveStick : MobileJoystickInput.AimStick) == stick;
			Vector2 offset = !active ? Vector2.Zero : telescope ? StargazingTouch.Movement : moving ? MobileJoystickInput.JoystickVector : MobileJoystickInput.AttackKnobOffset;
			if (CustomControlTextures.Draw(spriteBatch, stick.CustomTexture, stick.Center + offset * stick.Radius * .46f,
				new Vector2(stick.Radius * 2), active ? Color.White : color)) continue;
			if (stick.Appearance != null) {
				LauncherControlArtwork.DrawStyledStick(spriteBatch, stick.Appearance, stick.Center, stick.Radius, offset, color, active);
				continue;
			}
			NativeControlTheme.Stick(spriteBatch, stick.Role, stick.Center, stick.Radius, offset, color, active, textureName: stick.TextureName);
            if (!telescope && moving && config.JoystickUpJumps)
                NativeControlTheme.Legacy(spriteBatch, "MoveJumpHint", stick.Center - new Vector2(0, stick.Radius * .76f), 25f * layout.Scale, color);
        }

		if (telescope) return;
		foreach (MobileControlButton button in layout.Buttons) {
			if (inventoryOverlay ? !MobileJoystickInput.ShowOnInventoryOverlay(button) : !MobileJoystickInput.IsButtonAvailable(button)) continue;
			if (LauncherControlArtwork.DrawModButton(spriteBatch, button, color, MobileModKeybinds.IsHeld(button.ModKeybind))) continue;
			if (button.Launcher != null) { LauncherControlArtwork.Draw(spriteBatch, button, color); continue; }
			if (!inventoryOverlay && button.Id == null && button.Action is MobileControlAction.Inventory or MobileControlAction.Settings) {
				continue;
			}

			bool active = button.Action switch {
				MobileControlAction.ModKeybind => MobileModKeybinds.IsHeld(button.ModKeybind),
				MobileControlAction.KeyboardKey => MobileKeyboardBindings.IsHeld(button.KeyboardKey),
				MobileControlAction.PerformanceDisplay => MobilePerformanceHud.Visible,
				_ => MobileJoystickInput.IsActionDown(button.Action)
			};
			if (!MobileControlArtwork.ShowLockedTarget(button.Action) && CustomControlTextures.Draw(spriteBatch,
				button.CustomTexture, button.Center, new Vector2(button.Radius * 2), active ? Color.White : color)) continue;
			if (button.Appearance != null) {
				LauncherControlArtwork.DrawStyledButton(spriteBatch, button, color, active, live: true);
				continue;
			}
			if (MobileHudArtwork.DrawToolbar(button, MobileJoystickInput.IsActionDown(button.Action))) continue;
			if (button.Action == MobileControlAction.KeyboardKey) {
				DrawTexture(spriteBatch, button.TextureName, button.Center, button.Radius * 2f, active ? Color.White : color);
				MobileKeyboardBindings.DrawLabel(spriteBatch, button.KeyboardKey, button.Center, button.Radius * 1.65f,
					.65f * layout.Scale, active ? Color.White : color);
				continue;
			}
			if (button.Action == MobileControlAction.Grapple) {
				var grapple = MobileJoystickInput.ActiveGrapple;
				bool held = grapple.Active && (button.Id != null ? grapple.Button.Id == button.Id : grapple.Button.Center == button.Center);
				Vector2 center = button.Center;
				if (held) {
					DrawTexture(spriteBatch, "PhoneGrapplePad", center, button.Radius * 2.6f, new Color(26, 40, 48) * (color.A / 255f));
					center += grapple.KnobOffset * button.Radius;
				}
				MobileControlArtwork.DrawButton(spriteBatch, button.Action, center, button.Radius, held ? Color.White : color,
					held, textureName: button.TextureName);
				continue;
			}
			if (button.Action == MobileControlAction.Interact && MobileJoystickInput.InteractHeld
				&& MobileJoystickInput.InteractButton.Equals(button)) {
				if (MobileInteractionArtwork.HasTarget) {
					MobileControlArtwork.DrawButton(spriteBatch, button.Action, button.Center, button.Radius, Color.White, true, textureName: button.TextureName);
					continue;
				}
				NativeControlTheme.Stick(spriteBatch, MobileJoystickRole.Aim, button.Center, button.Radius * 1.4f,
					MobileJoystickInput.InteractKnobOffset, Color.White, true,
					itemOverride: MobileJoystickInput.GetPriorityRightClickOrHeldItem());
				continue;
			}
			if (button.Action != MobileControlAction.Heal && MobileControlArtwork.DrawButton(spriteBatch, button.Action, button.Center, button.Radius, color,
				active, textureName: GetButtonTexture(button))) continue;
			if (button.Action == MobileControlAction.Interact) {
				DrawItemButton(spriteBatch, button.Center, button.Radius, MobileJoystickInput.GetPriorityRightClickOrHeldItem(), active ? Color.White : color);
				continue;
			}

			if (button.Action == MobileControlAction.UseItem) {
				DrawItemButton(spriteBatch, button.Center, button.Radius, MobileJoystickInput.GetHeldItem(), active ? Color.White : color);
				continue;
			}

			if (button.Action == MobileControlAction.Heal) {
				Item heal = MobileControlArtwork.GetActionItem(MobileControlAction.Heal);
				if (heal != null) {
					MobileControlArtwork.DrawButton(spriteBatch, button.Action, button.Center, button.Radius, color, active, heal, GetButtonTexture(button));
				}
				else {
					MobileControlArtwork.DrawButton(spriteBatch, button.Action, button.Center, button.Radius, color * .45f);
				}
				continue;
			}

			DrawTexture(spriteBatch, GetButtonTexture(button), button.Center, button.Radius * 2f, active ? Color.White : color);
		}

		if (MobileJoystickInput.AimOnlyMode && !inventoryOverlay && !editingHud && !Main.mapFullscreen) {
			MobilePrecisionMagnifier.DrawWorldCross(spriteBatch, MobileJoystickInput.AimOnlyCursor, layout.Scale * 1.08f);
		} else if (MobileJoystickInput.ShowTouchCrosshair) {
			Vector2 crosshairPosition = MobileJoystickInput.TouchCrosshairPosition;
			MobilePrecisionMagnifier.DrawAimMarker(spriteBatch, crosshairPosition, layout.Scale * 1.08f);
		}
		if (MobileJoystickInput.GrappleHeld) {
			Vector2 origin = MobileWorldInteraction.ToScreen(Main.LocalPlayer.MountedCenter);
			Vector2 target = origin + MobileJoystickInput.ActiveGrapple.Direction * MobileJoystickInput.CharacterAimRadius;
			target.X = MathHelper.Clamp(target.X, 0f, PlayerInput.RealScreenWidth - 1f);
			target.Y = MathHelper.Clamp(target.Y, 0f, PlayerInput.RealScreenHeight - 1f);
			DrawTouchCrosshair(spriteBatch, target, layout.Scale, Color.White);
		}

		foreach (var radial in MobileJoystickInput.ActiveRadials) {
			if (!inventoryOverlay || MobileJoystickInput.ShowOnInventoryOverlay(radial.Button))
				DrawRadialControl(spriteBatch, color, radial);
		}
		DrawStatusText(spriteBatch, layout);
	}

	private void DrawMobileHotbar()
	{
		if (Main.mapFullscreen) return;
		if (Main.myPlayer < 0 || Main.myPlayer >= Main.maxPlayers) {
			return;
		}

		Player player = Main.LocalPlayer;
		if (!player.active || player.dead || player.ghost) {
			return;
		}

		SpriteBatch spriteBatch = Main.spriteBatch;
		BeginSmoothControls(spriteBatch);
		MobileJoystickConfig config = MobileJoystickConfig.Instance;
		MobileHotbarLayout layout = MobileJoystickLayout.CreateHotbarLayout(config);
		float scale = layout.EffectiveScale;
		Color buttonColor = Color.White * (config?.Opacity ?? 0.78f);

		if (config?.ControlLayout != MobileControlLayoutMode.Custom) {
			if (!MobileControlAvoidance.Obscures(layout.InventoryButton))
				DrawHotbarIcon(spriteBatch, layout.InventoryButton, "BackpackIcon", MobileJoystickInput.IsActionDown(MobileControlAction.Inventory), buttonColor);
			if (!MobileControlAvoidance.Obscures(layout.SettingsButton))
				DrawHotbarIcon(spriteBatch, layout.SettingsButton, "Settings", MobileJoystickInput.IsActionDown(MobileControlAction.Settings), buttonColor);
		}

		var pointer = new Point(Main.mouseX, Main.mouseY);
		for (int i = 0; i < MobileHotbarLayout.SlotCount; i++) {
			Rectangle slot = layout.GetSlot(i);
			bool selected = player.selectedItem == i;
			Item item = player.inventory[i];
			MobileInventorySystem.DrawMobileHotbarBackground(spriteBatch, slot, selected, item);
			if (!item.IsAir) {
				DrawItemInSlot(spriteBatch, item, slot, scale);
			}

			if (slot.Contains(pointer) && !MobileExternalUiSystem.BlocksInventory(pointer.ToVector2())) {
				player.mouseInterface = true;
				if (!MobileTouchInput.UsingTouch && !MobileMenuSystem.DrawingEditorHud) {
					if (!item.IsAir) {
						Main.HoverItem = item.Clone();
						Main.hoverItemName = item.Name;
						if (Main.mouseRight && Main.mouseRightRelease) {
							ItemSlot.RightClick(player.inventory, ItemSlot.Context.InventoryItem, i);
							Recipe.FindRecipes();
							Main.mouseRightRelease = false;
						}
					}
					if (Main.mouseLeft && Main.mouseLeftRelease) {
						if (Main.mouseItem.IsAir) player.selectedItem = i;
						else {
							ItemSlot.LeftClick(player.inventory, ItemSlot.Context.InventoryItem, i);
							Recipe.FindRecipes();
						}
						Main.mouseLeftRelease = false;
					}
				}
			}
		}
		MobileMenuSystem.RecordHudRegion(MobileInterfaceRegion.Hotbar, layout.Bounds);
	}

	private void DrawHotbarIcon(SpriteBatch spriteBatch, Rectangle bounds, string textureName, bool active, Color color)
	{
		DrawTexture(spriteBatch, textureName, bounds.Center.ToVector2(), bounds.Width * (active ? 0.88f : 0.8f), active ? Color.White : color);
	}

	private static void BeginSmoothControls(SpriteBatch spriteBatch)
	{
		// These layers use physical screen coordinates. Linear sampling hides the
		// uneven stair steps that fractional scaling would create with point sampling.
		spriteBatch.End();
		spriteBatch.Begin(SpriteSortMode.Deferred, BlendState.AlphaBlend, SamplerState.LinearClamp,
			DepthStencilState.None, RasterizerState.CullCounterClockwise);
	}

	private void DrawItemButton(SpriteBatch spriteBatch, Vector2 center, float radius, Item item, Color color)
	{
		DrawTexture(spriteBatch, "ItemButtonFrame", center, radius * 2.12f, color);
		DrawItemIcon(spriteBatch, item, center, radius * 1.35f, color);
	}

	private bool DrawTexture(SpriteBatch spriteBatch, string name, Vector2 center, float maxSize, Color color)
        => NativeControlTheme.Legacy(spriteBatch, name, center, maxSize, color);

	private void DrawTouchCrosshair(SpriteBatch spriteBatch, Vector2 center, float scale, Color color)
	{
		DrawTexture(spriteBatch, "AimReticle", center, 28f * scale, color);
	}

	private static string GetButtonTexture(MobileControlButton button) => button.TextureName;

	private static void DrawStatusText(SpriteBatch spriteBatch, MobileControlLayout layout)
	{
		string text = MobileJoystickInput.StatusText;
		if (string.IsNullOrWhiteSpace(text) || MobileJoystickInput.StatusTextOpacity <= 0f) {
			return;
		}

		float textScale = (text == MobileJoystickInput.AimModeLabel ? 3f : 1.5f) * MathHelper.Clamp(layout.Scale * 0.5f, .78f, 1.02f) * MobileUiMetrics.FontScale;
		float measuredWidth = FontAssets.MouseText.Value.MeasureString(text).X;
		if (measuredWidth > 0f) textScale = Math.Min(textScale, PlayerInput.RealScreenWidth * .92f / measuredWidth);
		Vector2 position = new(PlayerInput.RealScreenWidth * 0.5f, PlayerInput.RealScreenHeight * 0.705f);
		Utils.DrawBorderString(spriteBatch, text, position, Color.White * MobileJoystickInput.StatusTextOpacity, textScale, 0.5f, 0.5f);
	}

	private static void DrawSelectedItem(SpriteBatch spriteBatch, Vector2 center, float maxSize, Color color)
	{
		if (Main.myPlayer < 0 || Main.myPlayer >= Main.maxPlayers) {
			return;
		}

		DrawItemIcon(spriteBatch, Main.LocalPlayer.HeldItem, center, maxSize, color);
	}

	internal static void DrawItemIcon(SpriteBatch spriteBatch, Item item, Vector2 center, float maxSize, Color color)
	{
		if (item is { IsAir: false })
			MobileControlArtwork.DrawItemTypeIcon(spriteBatch, item.type, center, maxSize, color);
	}

	private static void DrawItemInSlot(SpriteBatch spriteBatch, Item item, Rectangle slot, float scale)
	{
		Vector2 center = slot.Center.ToVector2();
		MobileItemDrawing.DrawIcon(item, ItemSlot.Context.InventoryItem, spriteBatch, center, slot.Width / 52f * .9f, 32f, Color.White);

		if (item.stack > 1) {
			Utils.DrawBorderString(spriteBatch, FormatStack(item.stack), new Vector2(slot.X + 3f * scale, slot.Bottom - 15f * scale), Color.White, 0.72f * scale);
		}
	}

}
