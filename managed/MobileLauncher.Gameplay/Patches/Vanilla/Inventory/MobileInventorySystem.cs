using System;
using System.Collections.Generic;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Microsoft.Xna.Framework.Input;
using Terraria;
using Terraria.Audio;
using Terraria.GameContent;
using Terraria.GameInput;
using Terraria.ID;
using Terraria.ModLoader;
using Terraria.UI;
using ReLogic.Content;
using ReLogic.Graphics;

namespace MobileJoystick;

public partial class MobileInventorySystem : MobileSystem
{
	private int leftPage, rightPage = 1, recipeStart, equipmentPage, housingPage, lastChest = -1;
	private int touchId = -1, selectedSlot = -1;
	private bool nativeView, wasOpen, pointerDown, pointerPressed, pointerReleased, pointerCancelled, used, touchInput, nativeClickConsumed;
	private bool pointerNeedsRelease;
	private bool suppressOpeningPointer;
	private Vector2 pointer, pointerReleasePosition;
	private Vector2? pendingTouchPress;
	private ulong inputVersion, drawnVersion;
	private MobileInventoryLayout layout;
	private readonly Dictionary<string, Texture2D> textures = new();
	private readonly Item[] trashSlot = { new Item() };
	private static string T(string key) => MobileSettingsCatalog.Text(key);
	private static ulong InventoryUiTick => (ulong)(System.Diagnostics.Stopwatch.GetTimestamp() * (60.0 / System.Diagnostics.Stopwatch.Frequency));
	private static MobileInventorySystem Instance => MobileControlsSession.Get<MobileInventorySystem>();
	internal static bool Enabled => MobileJoystickConfig.Instance is { EnableMobileControls: true, UseMobileInventory: true };
	private static bool SpecialEditor => Main.CreativeMenu.Enabled || Main.LocalPlayer.creativeInterface
		|| RequiresNativeTileInventory() || Main.hairWindow || Main.editChest || Main.editSign;
	private static bool MobileShop => Main.npcShop > 0 && Main.LocalPlayer.talkNPC >= 0;
	internal static bool CanEditMobileInventory => Enabled && !PlayerInput.UsingGamepad && !MobileJoystickInput.AutoHiddenForKeyboardMouse && !Instance.nativeView && !SpecialEditor;
	internal static bool Active => Main.playerInventory && !Main.gameMenu && !Main.ingameOptionsWindow && !Main.inFancyUI
		&& CanEditMobileInventory && !MobileMenuSystem.EditingInterfaceLayout;
	internal static bool BlocksControl(Vector2 point) => Active && Instance.HitArea(point);
	internal static bool AllowsWorldItem => !Active || !Instance.HousingCursorActive && !Instance.inventoryToolsOpen && !Instance.infoPanelOpen
		&& !Instance.craftingCategoryOpen && !Instance.splitSource.HasValue && !Instance.dragSource.HasValue;
	internal static bool MinimapVisible => Instance.rightPage < 0 && Instance.display.Owner == null && !MobileShop && !Main.InReforgeMenu;
	private static readonly string[] LeftTabIcons = { "Bag", "House", "Pvp" };
	internal static bool OwnsContact(int id) => id >= 0 && Active
		&& (Instance.touchId == id || Instance.worldUseFinger == id || Instance.magicScrollFinger == id || Instance.magicDragFinger == id);
	internal static void OpenedFromControl()
	{
		// The newly visible bag tab must not receive the press that opened it.
		Instance.suppressOpeningPointer = true;
		Instance.pointerNeedsRelease = true;
	}
	internal static bool BlocksWorldUse => Active && (Instance.dragSource.HasValue || Instance.touchId >= 0
		|| (Instance.pointerDown && Instance.HitArea(Instance.pointer))
		|| Instance.HitArea(new Vector2(Main.mouseX, Main.mouseY)));
	private bool HitArea(Vector2 p) => MobileCalamityUiSystem.IsMachineSlot(p) || HitsInventoryUi(p);
	internal static bool HitsInventoryUi(Vector2 p) => Active && Instance.ContainsInventoryUi(p);
	private bool ContainsInventoryUi(Vector2 p)
	{
		if (MobileExternalUiSystem.BlocksInventory(p)) return false;
		Point point = p.ToPoint();
		if (infoPanelOpen) return true; // Outside taps dismiss the popup before reaching inventory or world controls.
		foreach (Rectangle area in visibleHitAreas) if (area.Contains(point)) return true;
		return recipeDetailsOpen && recipeDetailsBounds.Contains(point)
			|| splitSource.HasValue && (SplitPanel.Contains(point) || SplitTouchBounds.Contains(point))
			|| inventoryToolsOpen && InsideInventoryTools(point)
			|| craftingCategoryOpen && layout.CraftCategoryPanel(craftingExpanded).Contains(point);
	}

	// Publish only complete frames. Input, including drop-on-release, uses the same
	// physical rectangles as the controls that were last visible to the player.
	private HashSet<Rectangle> visibleHitAreas = new(), drawingHitAreas = new();
	private bool recordingHitAreas;
	private void RecordHitArea(Rectangle area)
	{
		if (recordingHitAreas && area.Width > 0 && area.Height > 0) drawingHitAreas.Add(area);
	}

	public override void Load()
	{
		if (!Main.dedServ) On_Main.DoDraw_UpdateCameraPosition += UpdateInventoryCamera;
		if (!Main.dedServ) On_Main.DrawInventory += DrawInventory;
		if (!Main.dedServ) IL_Main.DrawInterface_38_MouseCarriedObject += FilterTouchCarriedIcon;
		if (!Main.dedServ) On_Main.CanPauseGame += CanPauseInventoryUse;
	}
	public override void Unload()
	{
		EndShopRepeat();
		upperSkill = null;
		upperIcon = null;
		UnloadFargoLayout();
		UnloadStatsLayout();
		UnloadTrashHooks();
		EndEditorInventory();
		RestoreInventoryCamera();
		if (!Main.dedServ) On_Main.DoDraw_UpdateCameraPosition -= UpdateInventoryCamera;
		inventoryCamera.Reset();
		if (!Main.dedServ) On_Main.DrawInventory -= DrawInventory;
		if (!Main.dedServ) IL_Main.DrawInterface_38_MouseCarriedObject -= FilterTouchCarriedIcon;
		if (!Main.dedServ) On_Main.CanPauseGame -= CanPauseInventoryUse;
		textures.Clear();
		recipeDetailsClip.Dispose();
	}
	public override void OnWorldUnload()
	{
		display = default;
		EndEditorInventory();
		if (guideSession) CloseGuideSession();
		RestoreInventoryCamera();
		inventoryCamera.Reset();
		suppressOpeningPointer = false;
		nativeView = wasOpen = false;
		selectedSlot = -1;
		selectedEquipment = null;
		selectedEquipmentItem = null;
		touchId = -1;
		lastChest = -1;
		CancelInventoryGesture();
		leftPage = recipeStart = equipmentPage = housingPage = 0;
		rightPage = 1;
		craftingCategory = 9;
		selectedRecipe = -1;
		craftingSearch = "";
		craftingRecipes.Clear();
		cachedCraftNumAvailable = -1;
		craftingExpanded = true;
	}
	public override void ModifyInterfaceLayers(List<GameInterfaceLayer> layers)
	{
		if (!Active) return;
		RaiseStatsLayer(layers);
		RaiseModInventoryPanels(layers);
		foreach (var layer in layers)
			if (layer.Name is "Vanilla: Settings Button" or "Vanilla: Info Accessories Bar" || (!MinimapVisible && (layer.Name == "Vanilla: Resource Bars" || layer.Name == "Vanilla: Map / Minimap"))) layer.Active = false;
	}

	internal void DrawInventoryForeground() => DrawInventoryDragPreview();

	// Called after the controls' single touch sample in PostUpdateInput.
	internal void ReadPointer()
	{
		inputVersion++;
		if (Main.ingameOptionsWindow || MobileMenuSystem.EditingInterfaceLayout) {
			pendingTouchPress = null;
			ClearWorldUse();
			// Never deliver a menu contact (or a release from a previous drag) to an inventory slot.
			pointerDown = pointerPressed = pointerReleased = touchInput = dragging = splitSliding = false;
			touchId = -1;
			dragSource = null;
			heldCraftRecipe = -1;
			EndShopRepeat();
			pendingSelectedUse = explicitUseActive = false;
			pointerNeedsRelease = true;
			return;
		}
		if (!MobileShop) EndShopRepeat();
		if (Enabled && Main.InReforgeMenu && (!Main.playerInventory || Main.LocalPlayer.talkNPC < 0
			|| Main.LocalPlayer.chest != -1 || Main.npcShop != 0 || Main.InGuideCraftMenu))
			CloseReforge();
		UpdateGuideSession();
		pointerCancelled = false;
		if (!Main.playerInventory || !Main.hasFocus) {
			if (!Main.playerInventory) {
				visibleHitAreas.Clear();
				lastChest = -1;
				if (rightPage == 2) rightPage = 1;
			}
			suppressOpeningPointer = false;
			if (!Main.hasFocus) pointerNeedsRelease = true;
			pendingTouchPress = null;
			wasOpen = nativeView = pointerDown = false;
			pointerPressed = pointerReleased = touchInput = false;
			touchId = -1;
			CancelInventoryGesture();
			return;
		}
		if (!Active) CancelInventoryGesture();
		if (suppressOpeningPointer) {
			ClearWorldUse();
			suppressOpeningPointer = false;
			pointerDown = pointerPressed = touchInput = false;
			touchId = -1;
			return;
		}
		if (!wasOpen) { selectedSlot = Math.Clamp(Main.LocalPlayer.selectedItem, 0, 49); recipeStart = 0; wasOpen = true; }
		if (lastChest != Main.LocalPlayer.chest) {
			// A pending drag or item detail can still point into the previous container's array.
			CancelInventoryGesture();
			if (Main.LocalPlayer.chest != -1) rightPage = 2;
			else if (rightPage == 2) rightPage = 1;
			lastChest = Main.LocalPlayer.chest;
		}
		bool previous = pointerDown;
		bool previousTouch = touchInput;
		MouseState mouse = Mouse.GetState();
		if (touchId < 0) pointer = new(mouse.X, mouse.Y);
		if (mouse.LeftButton == ButtonState.Released) pointerNeedsRelease = false;
		bool hasTouch = false;
		foreach (var contact in MobileJoystickInput.ActiveContacts) {
			if (contact.Id >= 0) { hasTouch = true; break; }
		}
		// SDL's mouse follows one finger, which may still be holding a joystick.
		// Real contacts own their press/release edges; do not mix in that mouse.
		if (hasTouch) pointerNeedsRelease = true;
		pointerDown = !hasTouch && !previousTouch && !pointerNeedsRelease && mouse.LeftButton == ButtonState.Pressed;
		touchInput = false;
		foreach (var contact in MobileJoystickInput.ActiveContacts) {
			if (MobileJoystickInput.ContactBelongsToControl(contact)) continue;
			if (contact.Id < 0 || (touchId < 0 && (contact.State != Microsoft.Xna.Framework.Input.Touch.TouchLocationState.Pressed
				|| !HitArea(contact.Position) && !IsHousingRoomPosition(contact.Position)))
				|| (touchId >= 0 && touchId != contact.Id)) continue;
			if (touchId < 0) previous = false;
			touchId = contact.Id;
			pointer = contact.Position;
			pointerDown = !contact.IsReleased;
			pointerCancelled = contact.State == Microsoft.Xna.Framework.Input.Touch.TouchLocationState.Invalid;
			touchInput = true;
			if (contact.IsReleased) touchId = -1;
			break;
		}
		if (touchId >= 0 && !touchInput) { pointerDown = false; touchId = -1; pointerCancelled = true; }
		if (MobileTrackpad.Enabled) {
			bool cursorDown = MobileTrackpad.ReadPointer(ref pointer);
			if (!cursorDown) pointerNeedsRelease = false;
			pointerDown = cursorDown && !pointerNeedsRelease;
		}
		// Several input updates can precede a draw. Retain an edge until the
		// inventory consumes it instead of overwriting a quick tap's press.
		if (pointerDown && !previous && touchInput && !MobileTrackpad.Enabled && !pointerPressed)
			pendingTouchPress = pointer;
		pointerPressed |= pointerDown && !previous;
		if (!pointerReleased && !pointerDown && previous && !pointerCancelled) {
			pointerReleased = true;
			pointerReleasePosition = pointer;
		}
		UpdateWorldUse(!hasTouch && pointerDown && !previous);
		UpdateMagicStorageTouch();
		if (touchCursorItem != null) {
			if (Main.mouseItem.IsAir || !ReferenceEquals(touchCursorItem, Main.mouseItem)) touchCursorItem = null;
			else if (worldUseFinger >= 0) touchCursorPosition = cursorUsePosition;
			else if (touchInput || MobileTouchInput.UsingTouch && hasTouch) touchCursorPosition = pointer;
		}
		if (pointerCancelled) { pendingTouchPress = null; pointerPressed = pointerReleased = false; CancelInventoryGesture(); }
		if (!pointerDown && !Main.mouseRight) MobileInventoryNative.ResetCrafting();
		if (MobileJoystickInput.WasActionPressed(MobileControlAction.Interact)) RightClickSelectedItem();
		if (Active && HitArea(pointer)) Main.LocalPlayer.mouseInterface = true;
	}

	private void DrawInventory(On_Main.orig_DrawInventory orig, Main self)
	{
		if (MobileMenuSystem.EditingInterfaceLayout || Main.ingameOptionsWindow && Enabled && Main.playerInventory) return;
		if (!Main.ingameOptionsWindow) UpdateGuideSession();
		if (!Active) {
			EndShopRepeat();
			UpdateDisplayInventory(default);
			visibleHitAreas.Clear();
			orig(self);
			return;
		}
		UpdateDisplayInventory(DisplayInventory.Read(Main.LocalPlayer.tileEntityAnchor.GetTileEntity()));
		Recipe.GetThroughDelayedFindRecipes();
		layout = new(PlayerInput.RealScreenWidth, PlayerInput.RealScreenHeight);
		bool fresh = inputVersion != drawnVersion;
		used = !fresh;
		drawnVersion = inputVersion;
		Vector2 sampledPosition = pointer;
		bool sampledTouch = touchInput;
		// Render retained press edges at the captured finger's position, even if SDL's
		// primary pointer already belongs to another finger when this frame is drawn.
		if (pointerPressed && pendingTouchPress is Vector2 pressPosition) {
			pointer = pressPosition;
			touchInput = true;
		}
		int mouseX = Main.mouseX, mouseY = Main.mouseY;
		bool left = Main.mouseLeft, release = Main.mouseLeftRelease, right = Main.mouseRight, rightRelease = Main.mouseRightRelease;
		float scale = Main.inventoryScale;
		Color back = Main.inventoryBack;
		Begin();
		drawingHitAreas.Clear();
		recordingHitAreas = true;
		try {
			// Slot bounds, editor rectangles and touch samples are all in screen pixels.
			// Native slot callbacks also consult the screen and mouse state set by PlayerInput.
			PlayerInput.SetZoom_Unscaled();
			Main.mouseX = (int)pointer.X; Main.mouseY = (int)pointer.Y;
			Main.mouseLeft = fresh && pointerDown;
			Main.mouseLeftRelease = fresh && pointerPressed;
			bool inventoryRight = fresh && !touchInput && !WorldRightUseHeld;
			Main.mouseRight = inventoryRight && right;
			Main.mouseRightRelease = inventoryRight && rightRelease;
			Main.inventoryBack = Color.White;
			DrawInventoryFrame(fresh);
			(visibleHitAreas, drawingHitAreas) = (drawingHitAreas, visibleHitAreas);
		}
		finally {
			recordingHitAreas = false;
			bool consumeClick = ConsumeNativeClickRelease();
			pointer = sampledPosition;
			touchInput = sampledTouch;
			pendingTouchPress = null;
			pointerPressed = pointerReleased = false;
			toolsBlockFrame = false;
			PlayerInput.SetZoom_UI();
			Main.mouseX = mouseX; Main.mouseY = mouseY;
			// The mobile housing page owns room presses. The later native NPC-head layer sees the SDL mouse.
			Main.mouseLeft = left; Main.mouseLeftRelease = release && !consumeClick && !(left && HousingCursorActive);
			Main.mouseRight = right; Main.mouseRightRelease = rightRelease;
			Main.inventoryScale = scale; Main.inventoryBack = back;
			Main.spriteBatch.End();
			Main.spriteBatch.Begin(SpriteSortMode.Deferred, BlendState.AlphaBlend, SamplerState.LinearClamp,
				DepthStencilState.None, RasterizerState.CullCounterClockwise, null, Main.UIScaleMatrix);
		}
	}

	private void DrawInventoryFrame(bool fresh)
	{
		trashDropConsumed = false;
		if (rightPage != 1 || MobileShop || Main.InReforgeMenu) infoPanelOpen = false;
		bool phoneWasOpen = infoPanelOpen;
		BeginInventoryGestureFrame(fresh);
		if (!editorRendering && fresh && pointerPressed && !phoneWasOpen && !inventoryToolsOpen && !craftingCategoryOpen
			&& !dragSource.HasValue && MobileCalamityUiSystem.TryUseMachineSlot(pointer, Main.mouseItem, 0, true)) {
			used = true;
			ConsumeNativeClick();
			CloseRecipeDetails();
		}
		BeginInventoryToolsFrame();
		if (phoneWasOpen) {
			used = toolsBlockFrame = true;
			if (!editorRendering && fresh && pointerPressed && !layout.InfoPanel.Contains(pointer.ToPoint())) {
				infoPanelOpen = false;
				ConsumeNativeClick();
			}
		}
		if (!toolsBlockFrame && TrashPanelVisible && TrashPanelBounds.Contains(pointer.ToPoint()))
			toolsBlockFrame = true;
		if (pointerPressed) heldHint = null;
		if (itemDetailsSource.HasValue) ReadRecipeDetailsPointer();
		visibilityTicks.Clear();
		DrawNavigation();
		if (!editorRendering && !Main.playerInventory) return;
		if (rightPage != 0 && !itemDetailsSource.HasValue) CloseRecipeDetails();
		panelTextScale = layout.PanelPlacement(MobileInterfaceRegion.InventoryLeftPanel).Scale;
		if (leftPage == 0) DrawBag();
		else if (leftPage == 1) DrawHousing();
		else DrawPvp();
		panelTextScale = 1f;
		if (display.Owner != null) DrawDisplayInventory();
		else if (MobileShop) DrawShop();
		else if (Main.InReforgeMenu) DrawReforge();
		else if (rightPage is 0 or 1) {
			panelTextScale = layout.PanelPlacement(MobileInterfaceRegion.InventoryRightPanel).Scale;
			if (rightPage == 0) DrawCrafting();
			else { DrawInfoPhone(); DrawEquipment(); DrawEquipmentActions(); }
			panelTextScale = 1f;
		}
		else if (rightPage == 2 && Main.LocalPlayer.chest != -1) DrawContainer();
		DrawInventoryGesture(fresh);
		if (!editorRendering && Main.InReforgeMenu) Main.reforgeItem = reforgeSlot[0];
		SyncGuideQuerySlot();
		if (itemDetailsSource.HasValue) DrawRecipeDetails();
		if (!editorRendering && leftPage == 0) Main.LocalPlayer.trashItem = trashSlot[0];
		foreach (var tick in visibilityTicks) InventoryGlyph(tick.hidden ? "VisibilityOff" : "VisibilityOn", tick.bounds, Color.White, 1f);
		DrawInventoryTools(fresh);
		if (!toolsOpenAtFrameStart) DrawTrashPanel(fresh);
		if (infoPanelOpen) {
			used = !fresh || !phoneWasOpen;
			DrawInfoPanel();
		}
		DrawHeldInventoryHint();
	}

	private void CloseMobileInventory()
	{
		CancelInventoryGesture();
		touchId = -1;
		pointerPressed = pointerReleased = pointerDown = touchInput = false;
		pendingTouchPress = null;
		pointerNeedsRelease = true;
		ConsumeNativeClick();
		if (Main.playerInventory) Main.LocalPlayer.ToggleInv();
	}

	private void DrawNavigation()
	{
		for (int i = 0; i < LeftTabIcons.Length; i++) {
			int index = i;
			string label = i == 0 ? T("Inventory") : i == 1 ? T("Housing") : "PvP";
			if (NavigationButton(layout.LeftTab(i), LeftTabIcons[i], label, leftPage == i)) {
				if (i == 0 && leftPage == 0) { CloseMobileInventory(); return; }
				if (HousingCursorActive && index != 1) Main.instance.SetMouseNPC(-1, -1);
				leftPage = index; Main.EquipPage = index == 1 ? 1 : 0;
			}
		}
		if (display.Owner != null || MobileShop || Main.InReforgeMenu || guideSession) return;
		for (int i = 0; i < 2; i++) {
			if (NavigationButton(layout.RightTab(i), i == 0 ? "Craft" : "Equipment", i == 0 ? T("Crafting") : T("Equipment"), rightPage == i)) {
				if (i == 0 && rightPage == 0) ToggleCraftingSize();
				else rightPage = rightPage == i ? -1 : i;
			}
		}
		if (Main.LocalPlayer.chest != -1 && NavigationButton(layout.RightTab(2), "Bag", T("Container"), rightPage == 2)) {
			rightPage = 2;
			CloseRecipeDetails();
		}
	}

	private void DrawBag()
	{
		Player p = Main.LocalPlayer;
		for (int i = 0; i < 50; i++) {
			var r = layout.Inventory(i);
			Slot(p.inventory, ItemSlot.Context.InventoryItem, i, r);
		}
		Text(T("Coins"), layout.CoinAmmoLabel(ammo: false), .65f);
		Text(T("Ammo"), layout.CoinAmmoLabel(ammo: true), .65f);
		for (int i = 50; i < 58; i++) Slot(p.inventory, i < 54 ? 1 : 2, i, layout.CoinAmmo(i));
		bool hasSelection = selectedSlot >= 0 && !p.inventory[selectedSlot].IsAir;
		bool favorite = hasSelection && p.inventory[selectedSlot].favorited;
		if (IconButton(layout.LeftAction(1), favorite ? "Unfavorite" : "Favorite", favorite ? T("Unfavorite") : T("Favorite"), false, hasSelection))
			p.inventory[selectedSlot].favorited = !p.inventory[selectedSlot].favorited;
		DrawSplitButton();
		DrawTrashButton();
		DrawUpperSkill();
		if (IconButton(layout.LeftAction(3), "Settings", T("Settings"))) { IngameOptions.Open(); return; }
		if (IconButton(layout.LeftAction(6), "Sort", T("Sort"))) { ItemSorting.SortInventory(); Recipe.FindRecipes(); }
		if (IconButton(layout.LeftAction(7), QuickStackGlyph, T("QuickStackInventory"))) QuickStackInventory();
		if (IconButton(layout.LeftAction(8), "InventorySort", T("Tools"))) {
			CancelInventoryGesture();
			inventoryToolsOpen = true;
		}
		var trash = layout.Trash;
		trashSlot[0] = p.trashItem;
		Slot(trashSlot, ItemSlot.Context.TrashItem, 0, trash);
		DrawSelectedItemAction();
	}

	private void Slot(Item[] items, int context, int index, InventoryElement element, bool locked = false, Rectangle? hitBounds = null)
	{
		Rectangle r = element;
		SetSlotScale(r);
		var slot = new InventoryGestureSlot(items, context, index, hitBounds ?? r, locked);
		gestureSlots.Add(slot);
		bool hovering = Hover(slot.Bounds);
		if (hovering) {
			Main.LocalPlayer.mouseInterface = true;
			if (!used) {
				if (UseNativeInventoryClick) {
					if (!locked && touchInput && pointerPressed && !Main.mouseItem.IsAir) {
						ClickCursorSlot(slot, pointer);
					}
					else if (!locked || Main.mouseItem.IsAir) ItemSlot.Handle(items, context, index);
					else ItemSlot.MouseHover(items, Math.Abs(context), index);
				}
				else {
					ItemSlot.MouseHover(items, Math.Abs(context), index);
					if (pointerPressed && !splitSource.HasValue) {
						if (ReferenceEquals(items, Main.LocalPlayer.inventory) && index < 50) {
							selectedSlot = index;
							Main.LocalPlayer.selectedItem = index;
						}
						if (context is 8 or 9 or 10 or 11 or 12 or 16 or 17 or 18 or 19 or 20 or 33) SelectEquipment(slot);
						BeginInventoryDrag(slot);
						if (!items[index].IsAir && !MobileExternalUiSystem.FisherOpen) OpenItemDetails(slot);
					}
				}
				used = true;
			}
		}
		if (hovering) { Main.HoverItem = new Item(); Main.hoverItemName = ""; }
		bool dropTarget = IsHighlightedDropSlot(slot);
		bool bag = ReferenceEquals(items, Main.LocalPlayer.inventory) && index < 50;
		DrawPhoneSlot(items[index], context, index, element, locked, dropTarget && bag);
		if (dropTarget && !bag) Border(r, Color.Yellow);
	}
	private static void SetSlotScale(Rectangle r) => Main.inventoryScale = r.Width / (float)TextureAssets.InventoryBack.Value.Width;
	private bool Hover(Rectangle r)
	{
		RecordHitArea(r);
		return !editorRendering && !suppressOpeningPointer && (touchInput || !pointerNeedsRelease) && !toolsBlockFrame && !PlayerInput.IgnoreMouseInterface
			&& r.Contains(pointer.ToPoint()) && !MobileExternalUiSystem.BlocksInventory(pointer);
	}
	private bool Click(Rectangle r)
	{
		if (used || !pointerPressed || !Hover(r)) return false;
		used = true; ConsumeNativeClick();
		SoundEngine.PlaySound(SoundID.MenuTick);
		return true;
	}
	private void ConsumeNativeClick() { nativeClickConsumed = true; Main.mouseLeftRelease = false; }
	private bool ConsumeNativeClickRelease()
	{
		bool consumed = nativeClickConsumed;
		nativeClickConsumed = false;
		return consumed;
	}
	private static void Begin()
	{
		Main.spriteBatch.End();
		Main.spriteBatch.Begin(SpriteSortMode.Deferred, BlendState.AlphaBlend, SamplerState.LinearClamp,
			DepthStencilState.None, RasterizerState.CullCounterClockwise);
	}
	private Texture2D OriginalTexture(string name)
	{
		if (textures.TryGetValue(name, out var texture)) return texture;
		string path = "MobileJoystick/Assets/MobileInventory/" + name;
		return textures[name] = UiTextureAssets.HasAsset(path)
			? UiTextureAssets.Request(path, AssetRequestMode.ImmediateLoad).Value : null;
	}
	private bool IconButton(InventoryElement r, string icon, string hint, bool active = false, bool enabled = true)
	{
		string material = active ? "ToolSelected" : icon is "Favorite" or "Unfavorite" or "Sort" ? "Slot"
			: icon.StartsWith("QuickStack", StringComparison.Ordinal) || icon == "Settings" ? "SlotPink" : "Tool";
		InventoryButtonSurface(r, material, Color.White * .86f, enabled);
		Color tint = enabled ? Color.White : Color.White * .3f;
		if (!DrawElement(r, tint, icon)) {
			if (icon.StartsWith("Category", StringComparison.Ordinal)) DrawCraftCategoryGlyph(int.Parse(icon.AsSpan(8)), r, tint);
			else InventoryGlyph(icon, r, tint);
		} else if (icon == "VisibilityOff") {
			DrawVisibilitySlash(Main.spriteBatch, r.Bounds, tint, .82f);
		}
		Tooltip(r, hint);
		return enabled && Click(r);
	}
	private bool ControlIcon(Rectangle r, string name, string hint)
	{
		NativeControlTheme.Legacy(Main.spriteBatch, name, r.Center.ToVector2(), Math.Min(r.Width, r.Height), Color.White);
		Tooltip(r, hint);
		return Click(r);
	}
	private void Tooltip(Rectangle r, string hint)
	{
		if (!Hover(r)) return;
		Main.LocalPlayer.mouseInterface = true;
		if (pointerDown) { heldHint = hint; heldHintBounds = r; heldHintExpires = InventoryUiTick + 45; }
	}
	private bool TextButton(InventoryElement r, string label, bool active = false)
	{
		InventoryButtonSurface(r, active ? "ToolSelected" : "Tool", Color.White * .86f);
		if (!DrawElement(r, Color.White, active ? "ToolSelected" : "Tool")) Text(label, r, .75f);
		Tooltip(r, label);
		return Click(r);
	}
	private float panelTextScale = 1f;

	private void Text(string text, Rectangle r, float size = .8f, Color? color = null)
	{
		var font = FontAssets.MouseText.Value;
		float textScale = layout.Scale * panelTextScale;
		float scale = Math.Min(size * MobileUiMetrics.FontScale * textScale, Math.Max(1f, r.Width - 4 * textScale) / Math.Max(1, font.MeasureString(text).X));
		int top = int.MaxValue, bottom = int.MinValue;
		foreach (char c in text) if (!char.IsWhiteSpace(c) && font.SpriteCharacters.TryGetValue(c, out var g)) { top = Math.Min(top, g.Padding.Y); bottom = Math.Max(bottom, g.Padding.Y + g.Glyph.Height); }
		Vector2 pos = new(r.Center.X - font.MeasureString(text).X * scale / 2, r.Center.Y - (top == int.MaxValue ? font.LineSpacing / 2f : (top + bottom) / 2f) * scale);
		int edge = Math.Max(1, (int)layout.Scale);
		for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) if (x != 0 || y != 0)
			Main.spriteBatch.DrawString(font, text, pos + new Vector2(x * edge, y * edge), Color.Black, 0, Vector2.Zero, scale, SpriteEffects.None, 0);
		Main.spriteBatch.DrawString(font, text, pos, color ?? Color.White, 0, Vector2.Zero, scale, SpriteEffects.None, 0);
	}
}
