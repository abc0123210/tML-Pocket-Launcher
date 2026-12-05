using System;
using System.Collections.Generic;
using System.Linq;
using Microsoft.Xna.Framework;
using Terraria;
using Terraria.GameInput;

namespace MobileJoystick;

internal readonly struct MobileHotbarLayout
{
	public const int SlotCount = 10;
	private readonly MobileInterfaceLayoutProfile profile;
	private readonly Rectangle viewport;
	private readonly Rectangle defaultBounds;
	private readonly Rectangle usableBounds;
	private readonly MobileHotbarOrientation orientation;
	private readonly Rectangle inventoryBounds, settingsBounds;

	public MobileHotbarLayout(float scale, int slotSize, int padding, int startX, int startY, int sideButtonSize,
		MobileInterfaceLayoutProfile profile = null, int width = 0, int height = 0,
		Rectangle? usableBoundsOverride = null, MobileHotbarOrientation orientation = MobileHotbarOrientation.Vertical,
		Rectangle? customInventoryBounds = null, Rectangle? customSettingsBounds = null, bool useCustomButtons = false)
	{
		Scale = scale;
		SlotSize = slotSize;
		Padding = padding;
		StartX = startX;
		StartY = startY;
		SideButtonSize = sideButtonSize;
		this.orientation = orientation;
		viewport = new Rectangle(0, 0, width, height);
		usableBounds = usableBoundsOverride ?? viewport;
		inventoryBounds = useCustomButtons ? customInventoryBounds ?? Rectangle.Empty
			: new Rectangle(startX - padding - sideButtonSize, startY, sideButtonSize, sideButtonSize);
		settingsBounds = useCustomButtons ? customSettingsBounds ?? Rectangle.Empty
			: new Rectangle(startX - padding - sideButtonSize,
				startY + (slotSize + padding) * (orientation == MobileHotbarOrientation.Horizontal ? 1 : 4), sideButtonSize, sideButtonSize);
		defaultBounds = Rectangle.Union(GetSlot(0), GetSlot(SlotCount - 1));
		if (!inventoryBounds.IsEmpty) defaultBounds = Rectangle.Union(defaultBounds, inventoryBounds);
		if (!settingsBounds.IsEmpty) defaultBounds = Rectangle.Union(defaultBounds, settingsBounds);
		this.profile = profile;
	}

	public float Scale { get; }

	public int SlotSize { get; }

	public int Padding { get; }

	public int StartX { get; }

	public int StartY { get; }

	public int SideButtonSize { get; }
	public int Rows => orientation == MobileHotbarOrientation.Horizontal ? 1 : 5;

	public Rectangle InventoryButton => inventoryBounds.IsEmpty ? Rectangle.Empty : Apply(inventoryBounds);
	public Rectangle SettingsButton => settingsBounds.IsEmpty ? Rectangle.Empty : Apply(settingsBounds);
	public Rectangle Bounds => Apply(defaultBounds);

	internal (Vector2 Center, float Scale) TransformButton(Vector2 center)
	{
		if (profile?.Has(MobileInterfaceRegion.Hotbar) != true) return (center, 1f);
		var placement = MobileInterfaceLayoutProfile.Placement(profile.Get(MobileInterfaceRegion.Hotbar), defaultBounds, viewport, usableBounds);
		var origin = new Vector2(defaultBounds.Center.X, defaultBounds.Center.Y);
		return (placement.Center + (center - origin) * placement.Scale, placement.Scale);
	}

	public Rectangle GetSlot(int slotIndex)
	{
		int column = orientation == MobileHotbarOrientation.Horizontal ? slotIndex : slotIndex / Rows;
		int row = orientation == MobileHotbarOrientation.Horizontal ? 0 : slotIndex % Rows;
		return Apply(new Rectangle(StartX + column * (SlotSize + Padding), StartY + row * (SlotSize + Padding), SlotSize, SlotSize));
	}

	public float EffectiveScale => Scale * GetSlot(0).Width / SlotSize;

	private Rectangle Apply(Rectangle rectangle)
	{
		if (profile == null || !profile.Has(MobileInterfaceRegion.Hotbar)) return rectangle;
		return MobileInterfaceLayoutProfile.Transform(profile.Get(MobileInterfaceRegion.Hotbar), rectangle, defaultBounds, viewport, usableBounds);
	}
}

internal static class MobileJoystickLayout
{
	private const float HotbarLeftMargin = .047f;

	public static float GetControlScale(MobileJoystickConfig config)
		=> GetControlScale(config, PlayerInput.RealScreenWidth, PlayerInput.RealScreenHeight);

	internal static float GetControlScale(MobileJoystickConfig config, int width, int height)
	{
		float screenScale = Math.Min(height / 1080f, width / 1920f);
		return (config?.ControlScale ?? 1.8f) * screenScale;
	}

	public static MobileHotbarLayout CreateHotbarLayout(MobileJoystickConfig config)
		=> CreateHotbarLayout(config, PlayerInput.RealScreenWidth, PlayerInput.RealScreenHeight);

	internal static MobileHotbarLayout CreateHotbarLayout(MobileJoystickConfig config, int width, int height)
		=> CreateHotbarLayout(config, width, height, true);

	internal static MobileHotbarLayout CreateHotbarLayout(MobileJoystickConfig config, int width, int height, bool applyInterfaceLayout)
		=> CreateHotbarLayout(config, width, height, applyInterfaceLayout, null);

	internal static MobileHotbarLayout CreateHotbarLayout(MobileJoystickConfig config, int width, int height,
		bool applyInterfaceLayout, MobileInterfaceLayoutProfile profileOverride)
		=> CreateHotbarLayout(config, width, height, applyInterfaceLayout, profileOverride, null);

	internal static MobileHotbarLayout CreateHotbarLayout(MobileJoystickConfig config, int width, int height,
		bool applyInterfaceLayout, MobileInterfaceLayoutProfile profileOverride, Rectangle? usableBoundsOverride)
	{
		bool horizontal = config?.HotbarOrientation == MobileHotbarOrientation.Horizontal;
		float controlScale = GetControlScale(config, width, height);
		float upperRange = Math.Clamp((Main.UIScaleWanted - 1.5f) * 2f, 0f, 1f);
		float fit = Math.Min(width / (horizontal ? 590f : 166f), height / (horizontal ? 110f : 275f));
		if (!horizontal) {
			// Leave the lower control cluster clear when growing the five-row hotbar.
			float availableHeight = height - 244f * controlScale;
			fit = Math.Min(fit, Math.Max(controlScale, availableHeight / 275f));
		}
		float scale = Math.Min(controlScale * Math.Min(1f, MobileUiScale.Adjustment) * (1f + .15f * upperRange), fit);
		int slotSize = Math.Max(16, (int)(50f * scale));
		int padding = Math.Max(2, (int)(3f * scale));
		int sideButtonSize = Math.Max(1, (int)(slotSize * (38f / 50f)));
		int edge = Math.Max(4, (int)((config?.EdgePadding ?? 18) * scale * 0.5f));
		int startX = Math.Max(edge, (int)(width * HotbarLeftMargin)) + sideButtonSize + padding;
		int startY = Math.Max(4, (int)(6f * scale));
		MobileCustomPreset preset = GetCustomPreset(config);
		bool useCustomButtons = preset != null && !preset.UseMobileLayoutPositions;
		var (inventory, settings) = useCustomButtons ? FindHotbarButtons(preset) : (null, null);
		Rectangle inventoryBounds = GetHotbarButtonBounds(inventory, width, height, controlScale, scale);
		Rectangle settingsBounds = GetHotbarButtonBounds(settings, width, height, controlScale, scale);
		// Keep the same gap between a customized backpack button and the item slots.
		if (!inventoryBounds.IsEmpty && inventoryBounds.Left < startX && inventoryBounds.Right > edge
			&& inventoryBounds.Top < startY + (slotSize + padding) * 5 && inventoryBounds.Bottom > startY)
			startX = Math.Max(startX, inventoryBounds.Right + padding);

		int columns = horizontal ? 10 : 2;
		startX = Math.Clamp(startX, edge + sideButtonSize + padding,
			Math.Max(edge + sideButtonSize + padding, width - edge - columns * (slotSize + padding) + padding));
		return new MobileHotbarLayout(scale, slotSize, padding, startX, startY, sideButtonSize,
			applyInterfaceLayout ? profileOverride ?? MobileMenuSystem.InterfaceLayoutDraft ?? config?.InterfaceLayout : null, width, height,
			usableBoundsOverride,
			config?.HotbarOrientation ?? MobileHotbarOrientation.Vertical, inventoryBounds, settingsBounds, useCustomButtons);
	}

	private static (MobileCustomControl Inventory, MobileCustomControl Settings) FindHotbarButtons(MobileCustomPreset preset)
		=> (FindHotbarButton(preset, MobileControlAction.Inventory), FindHotbarButton(preset, MobileControlAction.Settings));

	private static MobileCustomControl FindHotbarButton(MobileCustomPreset preset, MobileControlAction action)
	{
		MobileCustomControl first = null;
		string defaultId = "button-" + action;
		string launcherBinding = "ACTION_" + action;
		foreach (var control in preset.Controls) {
			if (control.Kind != MobileCustomControlKind.Button) continue;
			if (control.Launcher == null ? control.Action != action
				: control.Launcher.Type != "button" || !control.Launcher.Flag("isVisible", true)
					|| (control.Launcher.String("keycode") != launcherBinding
						&& !(action == MobileControlAction.Settings && control.Launcher.String("keycode") == "KEYBOARD_ESCAPE"))) continue;
			if (control.Id == defaultId) return control;
			first ??= control;
		}
		return first;
	}

	private static Rectangle GetHotbarButtonBounds(MobileCustomControl control, int width, int height, float controlScale, float hotbarScale)
	{
		if (control == null) return Rectangle.Empty;
		float radius = GetCustomControlRadius(control, controlScale, height);
		float sizeFactor = hotbarScale / controlScale;
		Vector2 center = GetCustomControlCenter(control, width, height, radius, sizeFactor);
		Vector2 dimensions = control.Launcher?.Dimensions(height, control.Size) ?? default;
		return MobileControlAvoidance.Bounds(new MobileControlButton(control.Action, control.TextureName, center, radius * sizeFactor,
			launcher: control.Launcher, dimensions: dimensions * sizeFactor));
	}

	internal static MobileCustomPreset GetCustomPreset(MobileJoystickConfig config)
	{
		if (config?.ControlLayout == MobileControlLayoutMode.Custom
			&& config.CustomPresets != null && config.CustomPresets.Count > 0) {
			int selectedPreset = Math.Clamp(config.ActiveCustomPresetIndex, 0, config.CustomPresets.Count - 1);
			return config.CustomPresets[selectedPreset];
		}
		return null;
	}

	// The HUD layout is rebuilt by several callers every frame; reuse it until any input to it changes.
	private readonly record struct ControlsLayoutKey(MobileJoystickConfig Config, int Width, int Height, MobileCustomPreset Preset,
		List<MobileCustomControl> PresetControls, bool PresetUsesMobilePositions, int PresetControlCount, float ControlScale, int EdgePadding,
		float LeftOffsetX, float LeftOffsetY, float RightOffsetX, float RightOffsetY, MobileControlLayoutMode Mode, bool ShowTopButtons,
		bool ShowModHotkeyWheel, int ModWheelCount, MobileHotbarOrientation Orientation, float UiScaleWanted, float UiScaleAdjustment,
		MobileInterfaceLayoutProfile Profile, int ProfileVersion);

	private static bool hasCachedControlsLayout;
	private static ControlsLayoutKey cachedControlsLayoutKey;
	private static MobileControlLayout cachedControlsLayout;

	public static MobileControlLayout CreateControlsLayout(MobileJoystickConfig config, int width, int height, MobileCustomPreset customPreset = null)
	{
		if (MobileMenuSystem.EditingCustomControls || MobileMenuSystem.DrawingEditorScene) {
			hasCachedControlsLayout = false;
			return BuildControlsLayout(config, width, height, customPreset);
		}
		if (customPreset != null)
			return BuildControlsLayout(config, width, height, customPreset);

		MobileCustomPreset preset = GetCustomPreset(config);
		MobileInterfaceLayoutProfile profile = MobileMenuSystem.InterfaceLayoutDraft ?? config?.InterfaceLayout;
		MobileJoystickConfig active = config ?? MobileJoystickConfig.Instance;
		var key = new ControlsLayoutKey(active, width, height, preset, preset?.Controls, preset?.UseMobileLayoutPositions ?? false, preset?.Controls?.Count ?? 0,
			config?.ControlScale ?? 1.8f, config?.EdgePadding ?? 18,
			active?.LeftStickOffsetX ?? 0f, active?.LeftStickOffsetY ?? 0f, active?.RightStickOffsetX ?? 0f, active?.RightStickOffsetY ?? 0f,
			config?.ControlLayout ?? default, config?.ShowTopButtons ?? false, config?.ShowModHotkeyWheel ?? false, MobileModKeybinds.WheelSignature,
			config?.HotbarOrientation ?? MobileHotbarOrientation.Vertical,
			Main.UIScaleWanted, MobileUiScale.Adjustment, profile, profile?.Version ?? 0);
		if (hasCachedControlsLayout && key.Equals(cachedControlsLayoutKey)) return cachedControlsLayout;

		MobileControlLayout layout = BuildControlsLayout(config, width, height, null);
		cachedControlsLayoutKey = key;
		cachedControlsLayout = layout;
		hasCachedControlsLayout = true;
		return layout;
	}

	private static MobileControlLayout BuildControlsLayout(MobileJoystickConfig config, int width, int height, MobileCustomPreset customPreset)
	{
		float scale = GetControlScale(config, width, height);
		customPreset ??= GetCustomPreset(config);
		if (customPreset != null && !customPreset.UseMobileLayoutPositions)
			return CreateCustomControlsLayout(customPreset, width, height, scale, config);

		float edge = (config?.EdgePadding ?? 18) * scale * .5f;
		MobileHotbarLayout hotbar = CreateHotbarLayout(config, width, height);
		// Match the phone layout while keeping the clusters clear of the screen edges.
		float leftInset = Math.Max(width * .19f, 166f * scale + edge);
		float rightInset = Math.Max(width * .145f, 166f * scale + edge);
		float centerY = height - 104f * scale - edge;
		MobileJoystickConfig activeConfig = config ?? MobileJoystickConfig.Instance;
		Vector2 move = new(leftInset + (activeConfig?.LeftStickOffsetX ?? 0f), centerY + (activeConfig?.LeftStickOffsetY ?? 0f));
		Vector2 attack = new(width - rightInset + (activeConfig?.RightStickOffsetX ?? 0f), centerY + (activeConfig?.RightStickOffsetY ?? 0f));
		// Clamp the default clusters after applying saved offsets, keeping their buttons reachable.
		Vector2 margin = Vector2.Min(new Vector2(196f, 120f) * scale, new Vector2(width, height) * .5f);
		Vector2 maxCenter = new Vector2(width, height) - margin;
		move = Vector2.Clamp(move, margin, maxCenter);
		attack = Vector2.Clamp(attack, margin, maxCenter);
		float large = 32f * scale;
		float medium = 25f * scale;
		float small = 24f * scale;
		List<MobileControlButton> buttons = new() {
			new(MobileControlAction.Grapple, "GrappleHook", attack + new Vector2(-106f, -84f) * scale, large),
			new(MobileControlAction.Jump, "Jump", attack + new Vector2(122f, -84f) * scale, large),
			new(MobileControlAction.Mount, "Mount", attack + new Vector2(126f, 7f) * scale, small),
			new(MobileControlAction.TargetLockToggle, "TargetLockOn", attack + new Vector2(-104f, 80f) * scale, small),
			new(MobileControlAction.SmartCursor, "SmartCursor", attack + new Vector2(104f, 80f) * scale, small),
			new(MobileControlAction.Interact, "HeldItem", move + new Vector2(-106f, -84f) * scale, large),
			new(MobileControlAction.AimModeToggle, "AimUseMode", move + new Vector2(-96f, 80f) * scale, small),
			new(MobileControlAction.UseItem, "HeldItem", attack + new Vector2(-126f, 7f) * scale, medium),
			new(MobileControlAction.Inventory, "BackpackIcon", hotbar.InventoryButton.Center.ToVector2(), hotbar.InventoryButton.Width * .5f),
			new(MobileControlAction.Settings, "Settings", hotbar.SettingsButton.Center.ToVector2(), hotbar.SettingsButton.Width * .5f)
		};

		if (customPreset != null || config.ControlLayout == MobileControlLayoutMode.Advanced) {
			buttons.Add(new(MobileControlAction.QuickPotions, "QuickPotions", move + new Vector2(110f, -84f) * scale, large));
			buttons.Add(new(MobileControlAction.Zoom, "ZoomPair", move + new Vector2(104f, 80f) * scale, small));
		}
		else {
			buttons.Add(new(MobileControlAction.Heal, "Heal", move + new Vector2(110f, -84f) * scale, large));
			buttons.Add(new(MobileControlAction.Mana, "Mana", move + new Vector2(128f, 7f) * scale, small));
			buttons.Add(new(MobileControlAction.Buff, "Buff", move + new Vector2(106f, 80f) * scale, small));
			buttons.Add(new(MobileControlAction.ZoomOut, "ZoomOut", move + new Vector2(176f, 80f) * scale, 16f * scale));
			buttons.Add(new(MobileControlAction.ZoomIn, "ZoomIn", attack + new Vector2(-176f, 80f) * scale, 16f * scale));
		}

		if (config.ShowModHotkeyWheel) {
			IReadOnlyList<string> wheelKeys = MobileModKeybinds.WheelSlots;
			if (wheelKeys.Count > 0) {
				var radialActions = new MobileControlAction[4];
				var radialKeys = new string[4];
				for (int i = 0; i < 4; i++) {
					if (i < wheelKeys.Count) {
						radialActions[i] = MobileControlAction.ModKeybind;
						radialKeys[i] = wheelKeys[i];
					}
					else {
						radialActions[i] = MobileControlAction.Unbound;
						radialKeys[i] = string.Empty;
					}
				}
				Vector2 wheelCenter = (customPreset != null || config.ControlLayout == MobileControlLayoutMode.Advanced)
					? move + new Vector2(128f, 7f) * scale
					: attack + new Vector2(-176f, -64f) * scale;
				buttons.Add(new MobileControlButton(
					MobileControlAction.RadialMenu,
					"DirectionalArrowsOriginal",
					wheelCenter,
					small,
					id: "builtin-mod-hotkey-wheel",
					radialActions: radialActions,
					radialModKeybinds: radialKeys));
			}
		}

		buttons.Add(CreatePerformanceButton(config, width, height));
		if (config.ShowTopButtons) {
			for (int i = 0; i < 3; i++) {
				Rectangle bounds = GetToolbarButton(config, i, width, height);
				MobileControlAction action = i == 0 ? MobileControlAction.Chat : i == 1 ? MobileControlAction.MapStyle : MobileControlAction.Map;
				buttons.Add(new MobileControlButton(action, i == 0 ? "Chat" : i == 1 ? "MapStyle" : "Map", bounds.Center.ToVector2(), bounds.Width * 0.5f));
			}
		}

		var layout = new MobileControlLayout(move, 66f * scale, attack, 66f * scale, buttons.ToArray(), scale);
		if (customPreset == null) return layout;
		var skins = customPreset.Controls;
		for (int i = 0; i < layout.Buttons.Length; i++) {
			var button = layout.Buttons[i];
			var skin = skins.Find(c => c.Kind == MobileCustomControlKind.Button && c.Action == button.Action);
			if (skin != null)
				layout.Buttons[i] = new(button.Action, button.TextureName, button.Center, button.Radius,
					skin.Id, customTexture: skin.CustomTexture, appearance: skin.Appearance, name: skin.Name, showInInventory: skin.ShowInInventory);
		}
		var sticks = layout.Sticks.Select(stick => {
			var skin = skins.Find(c => c.Kind == MobileCustomControlKind.Joystick && c.JoystickRole == stick.Role);
			return skin == null ? stick : stick with { Id = skin.Id, CustomTexture = skin.CustomTexture, Appearance = skin.Appearance, ShowInInventory = skin.ShowInInventory };
		}).ToArray();
		return new(move, layout.JoystickRadius, attack, layout.AttackRadius, layout.Buttons, scale, sticks);
	}

	private static MobileControlLayout CreateCustomControlsLayout(MobileCustomPreset preset, int width, int height, float scale, MobileJoystickConfig config)
	{
		Vector2 move = Vector2.Zero;
		Vector2 aim = Vector2.Zero;
		float moveRadius = 0f;
		float aimRadius = 0f;
		List<MobileControlButton> buttons = new();
		List<MobileControlStick> sticks = new();
		var (inventory, settings) = FindHotbarButtons(preset);
		var hotbar = CreateHotbarLayout(config, width, height);
		foreach (MobileCustomControl control in preset.Controls) {
			float radius = GetCustomControlRadius(control, scale, height);
			bool followsHotbar = control == inventory || control == settings;
			float buttonScale = followsHotbar ? hotbar.Scale / scale : 1f;
			Vector2 center = GetCustomControlCenter(control, width, height, radius, buttonScale);
			if (followsHotbar) {
				var placement = hotbar.TransformButton(center);
				center = placement.Center;
				buttonScale *= placement.Scale;
			}
			radius *= buttonScale;
			if (control.Launcher != null) {
				var actionForButton = control.Launcher.Flag("nativeButton") && control.Launcher.Type == "button"
					? control.Action : MobileControlAction.LauncherControl;
				if (control.Launcher.Flag("isVisible", true)) buttons.Add(new MobileControlButton(actionForButton, "", center, radius, control.Id,
					modKeybind: control.ModKeybind, keyboardKey: control.KeyboardKey,
					launcher: control.Launcher, dimensions: control.Launcher.Dimensions(height, control.Size) * buttonScale, customTexture: control.CustomTexture, name: control.Name,
					showInInventory: control.ShowInInventory));
				continue;
			}
			if (control.Kind == MobileCustomControlKind.Joystick) {
				float joystickRadius = radius;
				sticks.Add(new(control.Id, control.JoystickRole, center, radius, control.TextureName, control.CustomTexture, control.Appearance, control.ShowInInventory));
				if (control.JoystickRole == MobileJoystickRole.Grapple)
					buttons.Add(new(MobileControlAction.Grapple, "GrappleHook", center, radius, control.Id, customTexture: control.CustomTexture,
						showInInventory: control.ShowInInventory));
				if (control.JoystickRole == MobileJoystickRole.Move && moveRadius == 0f) {
					move = center;
					moveRadius = joystickRadius;
				}
				else if (control.JoystickRole == MobileJoystickRole.Aim && aimRadius == 0f) {
					aim = center;
					aimRadius = joystickRadius;
				}
				continue;
			}

			MobileControlAction action = control.Kind == MobileCustomControlKind.RadialMenu
				? MobileControlAction.RadialMenu : control.Action;
			string textureName = string.IsNullOrWhiteSpace(control.TextureName) ? GetDefaultTexture(action) : control.TextureName;
			float buttonRadius = radius;
			buttons.Add(new MobileControlButton(action, textureName, center, buttonRadius, control.Id,
				control.Kind == MobileCustomControlKind.RadialMenu ? control.RadialActions : null, control.ModKeybind, control.RadialModKeybinds,
				keyboardKey: control.KeyboardKey, radialKeyboardKeys: control.RadialKeyboardKeys, customTexture: control.CustomTexture,
				appearance: control.Appearance, name: control.Name, showInInventory: control.ShowInInventory));
		}

		if (!buttons.Exists(button => button.Action == MobileControlAction.PerformanceDisplay))
			buttons.Add(CreatePerformanceButton(config, width, height));
		return new MobileControlLayout(move, moveRadius, aim, aimRadius, buttons.ToArray(), scale, sticks);
	}

	internal static Vector2 GetCustomControlCenter(MobileCustomControl control, int width, int height, float radius, float hotbarFactor = 1f)
	{
		Vector2 center = control.Launcher?.Center(control, width, height) ?? new Vector2(control.X * width, control.Y * height);
		if (hotbarFactor != 1f) {
			// Scale preset offsets around the same left margin used by the slots.
			Vector2 anchor = new(width * HotbarLeftMargin, 0f);
			center = anchor + (center - anchor) * hotbarFactor;
		}
		if (control.Launcher == null) return ClampCustomControlCenter(center, radius * hotbarFactor, width, height);
		Vector2 size = control.Launcher.Dimensions(height, control.Size) * hotbarFactor;
		float angle = MathHelper.ToRadians(control.Launcher.Number("rotation"));
		float cos = MathF.Abs(MathF.Cos(angle)), sin = MathF.Abs(MathF.Sin(angle));
		Vector2 half = Vector2.Min(new Vector2(width, height) * .5f,
			new Vector2(size.X * cos + size.Y * sin, size.Y * cos + size.X * sin) * .5f);
		return Vector2.Clamp(center, half, new Vector2(width, height) - half);
	}

	internal static float GetCustomControlRadius(MobileCustomControl control, float scale, int height = 0)
		=> control.Launcher != null ? Math.Max(control.Launcher.Number("width", .2f), control.Launcher.Number("height", .2f)) * (height > 0 ? height : PlayerInput.RealScreenHeight) * control.Size / 2
			: (control.Kind == MobileCustomControlKind.Joystick ? 66f : 24f) * scale
			* (control.Kind != MobileCustomControlKind.Joystick && control.Action == MobileControlAction.Inventory
				? Math.Max(1f, control.Size) : control.Size);

	internal static Vector2 ClampCustomControlCenter(Vector2 center, float radius, int width, int height, MobileJoystickConfig config = null)
	{
		float insetX = Math.Min(radius, width * .5f);
		float insetY = Math.Min(radius, height * .5f);
		return new Vector2(Math.Clamp(center.X, insetX, width - insetX), Math.Clamp(center.Y, insetY, height - insetY));
	}

	internal static string GetDefaultTexture(MobileControlAction action) => action switch {
		MobileControlAction.Jump => "Jump",
		MobileControlAction.Grapple => "GrappleHook",
		MobileControlAction.Heal => "Heal",
		MobileControlAction.Mana => "Mana",
		MobileControlAction.Buff => "Buff",
		MobileControlAction.Mount => "Mount",
		MobileControlAction.SmartCursor or MobileControlAction.SmartInteract => "SmartCursor",
		MobileControlAction.AimModeToggle => "AimUseMode",
		MobileControlAction.TargetLockToggle => "TargetLockOn",
		MobileControlAction.Interact or MobileControlAction.UseItem => "ItemButtonFrame",
		MobileControlAction.Inventory => "BackpackIcon",
		MobileControlAction.Map => "Map",
		MobileControlAction.MapStyle or MobileControlAction.MapAlphaCycle => "MapStyle",
		MobileControlAction.Settings or MobileControlAction.ToggleGameControls => "Settings",
		MobileControlAction.TogglePointerMode or MobileControlAction.PerformanceDisplay or MobileControlAction.ShowKeyboard
			or MobileControlAction.PreviousHotbarSlot or MobileControlAction.NextHotbarSlot or MobileControlAction.MouseMiddle or MobileControlAction.MouseLeftAndRight => "PhoneTealCircle",
		MobileControlAction.Chat => "ChatBubble",
		MobileControlAction.ZoomIn => "ZoomIn",
		MobileControlAction.ZoomOut => "ZoomOut",
		MobileControlAction.QuickPotions => "QuickPotions",
		MobileControlAction.Zoom => "ZoomPair",
		MobileControlAction.RadialMenu => "DirectionalArrowsOriginal",
		MobileControlAction.SwapUseInteract => "ItemButtonFrame",
		MobileControlAction.CycleUseProfile or MobileControlAction.AutoSelect => "SmartCursor",
		MobileControlAction.QuickMount => "Mount",
		MobileControlAction.Loadout1 or MobileControlAction.Loadout2 or MobileControlAction.Loadout3 or MobileControlAction.SwitchLoadout => "BackpackIcon",
		_ => "ItemButtonFrame"
	};

	private static MobileControlButton CreatePerformanceButton(MobileJoystickConfig config, int width, int height)
	{
		Rectangle bounds = GetToolbarButton(config, -1, width, height);
		return new(MobileControlAction.PerformanceDisplay, "PhoneTealCircle", bounds.Center.ToVector2(), bounds.Width * .5f);
	}

	public static Rectangle GetToolbarButton(MobileJoystickConfig config, int index, int width, int height)
	{
		float scale = GetControlScale(config, width, height);
		int size = (int)(40f * scale);
		int edge = Math.Max(4, (int)(config.EdgePadding * scale * 0.5f));
		return new Rectangle(width - edge - size * (3 - index), Math.Max(4, (int)(6f * scale)), size, size);
	}

	public static Rectangle GetMinimapBounds(MobileJoystickConfig config, int width, int height)
	{
		var layout = new MobileInventoryLayout(width, height, config?.EdgePadding ?? 18, MobileMenuSystem.InterfaceLayoutDraft ?? config?.InterfaceLayout);
		return layout.PlacedBounds(MobileInterfaceRegion.Minimap);
	}

	internal static Rectangle DefaultMinimapBounds(MobileJoystickConfig config, int width, int height)
	{
		float scale = GetControlScale(config, width, height);
		int mapWidth = (int)(200f * scale);
		int mapHeight = (int)(128f * scale);
		int edge = Math.Max(4, (int)((config?.EdgePadding ?? 18) * scale * .5f));
		int centerX = width - edge - (int)(40f * scale) - (mapWidth + 1) / 2;
		int centerY = (int)(64f * scale) + mapHeight / 2;
		int size = Math.Max(1, (int)MathF.Round(240f * Main.UIScale * Main.MapScale));
		return new Rectangle(centerX - size / 2, centerY - size / 2, size, size);
	}
}
