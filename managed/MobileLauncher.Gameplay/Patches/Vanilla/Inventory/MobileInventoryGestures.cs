using System;
using System.Collections.Generic;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Microsoft.Xna.Framework.Input;
using Mono.Cecil.Cil;
using MonoMod.Cil;
using Terraria;
using Terraria.GameContent;
using Terraria.ID;
using Terraria.ModLoader;
using Terraria.UI;

namespace MobileJoystick;

public partial class MobileInventorySystem
{
	private readonly record struct InventoryGestureSlot(Item[] Items, int Context, int Index, Rectangle Bounds, bool Locked)
	{
		public Item Item => Items[Index];
		public bool Accepts(Item candidate)
		{
			// The native dye action checks the item only when executing the swap.
			if (Context is ItemSlot.Context.DisplayDollDye or ItemSlot.Context.HatRackDye && candidate.dye <= 0 && !candidate.IsAir)
				return false;
			return ItemSlot.PickItemMovementAction(Items, Context, Index, candidate) >= 0;
		}
		public bool SameSlot(InventoryGestureSlot other) => ReferenceEquals(Items, other.Items) && Index == other.Index;
	}

	private readonly List<InventoryGestureSlot> gestureSlots = new();
	private InventoryGestureSlot? dragSource, splitSource;
	private Item dragItem, splitItem;
	private int dragStack, dragAmount, dragType, dragPrefix, splitStack, splitAmount, splitType, splitPrefix;
	private Vector2 dragStart;
	private Item touchCursorItem;
	private Vector2 touchCursorPosition;
	private ulong dragStartedAt;
	private InventoryGestureSlot? lastTappedSlot;
	private Item lastTappedItem;
	private long lastItemTapMs;
	private const ulong InspectHoldTicks = 24;
	private bool dragging, splitSliding;
	private bool pendingSelectedUse;
	private int worldUseFinger = -1;
	private bool worldUsePressed, usingCursorItem, worldUseRight, worldRightStarted;
	private bool worldChestTouch, worldChestPending;
	private const int TrackpadWorldContact = int.MaxValue;
	private const int MouseWorldContact = int.MaxValue - 1;
	private bool trackpadWasDown;
	private Point worldChestTile;
	internal static bool WorldChestHeld => WorldUseHeld && Instance.worldChestTouch;

	internal static bool TryTakeWorldChestPress(out Point tile)
	{
		tile = Instance.worldChestTile;
		if (!WorldChestHeld || !Instance.worldChestPending) return false;
		Instance.worldChestPending = false;
		return true;
	}
	private Vector2 cursorUsePosition;
	private int cursorUseType, worldUseSlot;
	internal static bool WorldUseHeld => Active && Instance.worldUseFinger >= 0;
	internal static bool WorldLeftUseHeld => WorldUseHeld && !Instance.worldUseRight;
	internal static bool WorldRightUseHeld => WorldUseHeld && Instance.worldUseRight;
	internal static bool WorldRightUseStarted => WorldRightUseHeld && Instance.worldRightStarted;
	internal static Vector2 WorldUsePosition => Instance.cursorUsePosition;

	private void ClearWorldUse()
	{
		worldUseFinger = -1;
		worldUsePressed = worldUseRight = worldRightStarted = worldChestTouch = worldChestPending = false;
	}

	internal static void ConsumeMachineWorldUse()
	{
		if (WorldChestHeld) Instance.ClearWorldUse();
	}

	private bool CanUseOutsideBag => Active && Main.hasFocus && !Main.mapFullscreen && !HousingCursorActive
		&& display.Owner == null && Main.LocalPlayer.talkNPC < 0 && !MobileChatSystem.IsOpen && !Main.drawingPlayerChat
		&& !inventoryToolsOpen && !infoPanelOpen && !craftingCategoryOpen && !dragSource.HasValue && !splitSource.HasValue && touchId < 0;

	private bool WorldItemStillSelected(Player player) => worldChestTouch || (usingCursorItem
		? !Main.mouseItem.IsAir && Main.mouseItem.type == cursorUseType
		: Main.mouseItem.IsAir && player.selectedItem == worldUseSlot && player.inventory[worldUseSlot].type == cursorUseType);

	private void UpdateWorldUse(bool mousePressed)
	{
		worldRightStarted = false;
		var player = Main.LocalPlayer;
		Vector2 padPosition = default;
		bool padDown = MobileTrackpad.Enabled && MobileTrackpad.ReadPointer(ref padPosition);
		bool padStart = padDown && !trackpadWasDown;
		trackpadWasDown = padDown;
		if (!CanUseOutsideBag || player.dead || player.noItems || player.CCed
			|| worldUseFinger >= 0 && !WorldItemStillSelected(player)) { ClearWorldUse(); return; }
		if (MobileTrackpad.Enabled) {
			if (padDown && Accept(TrackpadWorldContact, padPosition, padStart)) return;
		}
		else {
			foreach (var contact in MobileJoystickInput.ActiveContacts) {
				if (contact.IsReleased || MobileJoystickInput.ContactBelongsToControl(contact)) continue;
				int id = contact.Id < 0 ? MouseWorldContact : contact.Id;
				if (Accept(id, contact.Position, contact.State == Microsoft.Xna.Framework.Input.Touch.TouchLocationState.Pressed)) return;
			}
			// A physical mouse still works when mouse-to-touch simulation is disabled.
			if (MobileJoystickInput.ActiveContacts.Count == 0 && pointerDown && IsWorldDropPosition(pointer)
				&& Accept(MouseWorldContact, pointer, mousePressed)) return;
		}
		// Short taps can finish between paused input polls. Deliver one action to the
		// next player update, then release. Entering a panel cancels it in Accept.
		if (!worldUsePressed && !worldChestPending) ClearWorldUse();

		bool Accept(int id, Vector2 p, bool started) {
			if (worldUseFinger >= 0 ? id != worldUseFinger : !started) return false;
			if (p.X < 0 || p.Y < 0 || p.X >= Terraria.GameInput.PlayerInput.RealScreenWidth || p.Y >= Terraria.GameInput.PlayerInput.RealScreenHeight
				|| HitArea(p) || MobileCalamityUiSystem.IsMachineSlot(p) || MobileExternalUiSystem.BlocksInventory(p)) {
				if (id == worldUseFinger) ClearWorldUse();
				return false;
			}
			if (worldUseFinger < 0) {
				usingCursorItem = !Main.mouseItem.IsAir;
				worldUseSlot = player.selectedItem;
				worldChestTile = MobileWorldInteraction.ToWorld(p).ToTileCoordinates();
				worldChestTouch = worldChestPending = MobileWorldInteraction.IsWorldChest(worldChestTile);
				// Terraria's alternate-use check excludes the mouse item (slot 58).
				bool right = worldChestTouch || !usingCursorItem && MobileJoystickInput.AimRightClickMode;
				if (!worldChestTouch && !usingCursorItem && ((uint)worldUseSlot >= 50 || !right && player.inventory[worldUseSlot].IsAir)) return false;
				worldUseRight = worldRightStarted = right;
				cursorUseType = worldChestTouch ? 0 : usingCursorItem ? Main.mouseItem.type : player.inventory[worldUseSlot].type;
				worldUseFinger = id;
				worldUsePressed = true;
			}
			cursorUsePosition = p;
			return true;
		}
	}

	internal static bool ApplyCursorUse(Player player)
	{
		var inventory = Instance;
		if (inventory.worldUseFinger < 0 || player.whoAmI != Main.myPlayer) return false;
		if (!inventory.CanUseOutsideBag || !inventory.WorldItemStillSelected(player) || player.dead || player.noItems || player.CCed) {
			inventory.ClearWorldUse();
			return false;
		}
		// Vanilla's dropItemCheck selects cursor slot 58 after SetControls and handles consumption.
		MobileWorldInteraction.SetPointer(inventory.cursorUsePosition);
		player.mouseInterface = Main.blockMouse = false;
		if (inventory.worldUsePressed) player.delayUseItem = false;
		player.controlUseTile = inventory.worldUseRight;
		player.controlUseItem = !inventory.worldUseRight;
		if (inventory.worldUseRight) {
			if (inventory.worldUsePressed) player.releaseUseTile = true;
		}
		else if (inventory.worldUsePressed) player.releaseUseItem = true;
		inventory.worldUsePressed = false;
		inventory.explicitUseActive = true;
		inventory.explicitUseGrace = 2;
		return true;
	}
	private bool explicitUseActive;
	private int explicitUseGrace;
	internal static bool HasItemGesture => Active && Instance.dragSource.HasValue;

	private bool CanPauseInventoryUse(On_Main.orig_CanPauseGame orig)
	{
		if (MobileChatSystem.IsOpen) return false;
		// Vanilla blocks every mouse UI while itemAnimation > 0. Finish the
		// existing attack before autopause freezes that timer indefinitely.
		if (Active && Main.autoPause && (Main.LocalPlayer.itemAnimation > 0 || Main.LocalPlayer.itemTime > 0)) return false;
		if (Main.hasFocus && (WorldUseHeld || MobileJoystickInput.InventoryGameplayControls && MobileJoystickInput.HasAnyControlTouch)) return false;
		if (Active && (pendingSelectedUse || explicitUseActive)) {
			if (pendingSelectedUse || explicitUseGrace-- > 0 || Main.LocalPlayer.itemAnimation > 0) return false;
			explicitUseActive = false;
		}
		return orig();
	}

	internal static bool ConsumeSelectedUse()
	{
		bool pending = Active && Instance.pendingSelectedUse;
		Instance.pendingSelectedUse = false;
		if (pending) { Instance.explicitUseActive = true; Instance.explicitUseGrace = 2; }
		return pending;
	}

	private bool UseNativeInventoryClick => !Main.mouseItem.IsAir || Main.mouseRight
		|| Main.keyState.IsKeyDown(Keys.LeftShift) || Main.keyState.IsKeyDown(Keys.RightShift)
		|| Main.keyState.IsKeyDown(Keys.LeftControl) || Main.keyState.IsKeyDown(Keys.RightControl)
		|| Main.keyState.IsKeyDown(Keys.LeftAlt) || Main.keyState.IsKeyDown(Keys.RightAlt);
	private Rectangle SplitPanel => layout.Within(MobileInterfaceRegion.StackSplit, 104, 200, 258, 60);
	private Rectangle SplitOutput => layout.SplitOutput;
	private Rectangle SplitTrack => layout.SplitTrack;
	private Rectangle SplitTouchBounds {
		get {
			var r = SplitTrack;
			r.Inflate(Math.Max(1, r.Height / 3), Math.Max(1, r.Height * 4 / 3));
			return r;
		}
	}

	private void CancelInventoryGesture()
	{
		lastTappedSlot = null;
		lastTappedItem = null;
		selectedShopSlot = selectedShopNpc = -1;
		selectedShopStock = null;
		EndShopRepeat();
		inventoryToolsOpen = false;
		infoPanelOpen = false;
		trashOpen = false;
		heldHint = null;
		touchCursorItem = null;
		ClearWorldUse();
		ClearMagicStorageTouch();
		CloseRecipeDetails();
		dragSource = splitSource = null;
		dragItem = splitItem = null;
		dragging = splitSliding = false;
		pendingSelectedUse = false;
		explicitUseActive = false;
		explicitUseGrace = 0;
		heldCraftRecipe = -1;
		craftingCategoryOpen = false;
	}

	private void BeginInventoryDrag(InventoryGestureSlot source, int amount = 0)
	{
		if (source.Item.IsAir) { lastTappedSlot = null; return; }
		dragSource = source;
		dragItem = source.Item;
		dragStack = source.Item.stack;
		dragType = source.Item.type;
		dragPrefix = source.Item.prefix;
		dragAmount = amount;
		dragStart = pointer;
		dragStartedAt = InventoryUiTick;
		dragging = false;
	}

	private void BeginInventoryGestureFrame(bool fresh)
	{
		gestureSlots.Clear();
		if (!fresh) return;
		if (dragSource.HasValue && (!ReferenceEquals(dragSource.Value.Item, dragItem) || dragItem.stack != dragStack
			|| dragItem.type != dragType || dragItem.prefix != dragPrefix))
			dragSource = null;
		if (splitSource.HasValue && (!ReferenceEquals(splitSource.Value.Item, splitItem) || splitItem.stack != splitStack
			|| splitItem.type != splitType || splitItem.prefix != splitPrefix))
			splitSource = null;
		if (pointerDown || pointerReleased) UpdateDragDistance(pointerReleased ? pointerReleasePosition : pointer);
		if (!splitSource.HasValue) return;
		if (pointerPressed && SplitOutput.Contains(pointer.ToPoint()) && Main.mouseItem.IsAir) {
			BeginInventoryDrag(splitSource.Value, splitAmount);
			used = true;
		}
		if (pointerPressed && SplitTouchBounds.Contains(pointer.ToPoint())) splitSliding = true;
		if (splitSliding && pointerDown) {
			splitAmount = Math.Clamp((int)MathF.Round((pointer.X - SplitTrack.X) / SplitTrack.Width * splitStack), 1, splitStack - 1);
			used = true;
		}
		if (!pointerDown) splitSliding = false;
		if (SplitPanel.Contains(pointer.ToPoint())) used = true;
	}

	private void UpdateDragDistance(Vector2 position)
	{
		if (dragging || !dragSource.HasValue || Vector2.DistanceSquared(position, dragStart) < 64 * layout.Scale * layout.Scale) return;
		dragging = true;
		lastTappedSlot = null;
		CloseRecipeDetails();
	}

	private void DrawSplitButton()
	{
		bool available = selectedSlot >= 0 && selectedSlot < 50 && Main.LocalPlayer.inventory[selectedSlot].stack > 1;
		if (!IconButton(layout.LeftAction(2), "Split", splitSource.HasValue ? T("CancelSplit") : T("SplitStack"), splitSource.HasValue, available || splitSource.HasValue)) return;
		if (splitSource.HasValue) { splitSource = null; return; }
		OpenSelectedSplit();
	}

	private void OpenSelectedSplit()
	{
		Rectangle r = layout.Inventory(selectedSlot);
		splitSource = new InventoryGestureSlot(Main.LocalPlayer.inventory, 0, selectedSlot, r, false);
		splitItem = splitSource.Value.Item;
		splitStack = splitItem.stack;
		splitType = splitItem.type;
		splitPrefix = splitItem.prefix;
		splitAmount = Math.Clamp(splitStack / 2, 1, splitStack - 1);
	}

	private void RightClickSelectedItem()
	{
		if (!Active || leftPage != 0 || (uint)selectedSlot >= 50 || touchId >= 0 || dragSource.HasValue || splitSource.HasValue
			|| inventoryToolsOpen || infoPanelOpen || craftingCategoryOpen || !Main.mouseItem.IsAir) return;
		Player player = Main.LocalPlayer;
		if (ItemLoader.CanRightClick(player.inventory[selectedSlot]))
			MobileJoystickInput.UseRightClickItem(player, selectedSlot);
	}

	private static Rectangle ActionInset(Rectangle bounds, int x, int y, int w, int h) => new(
		bounds.X + bounds.Width * x / 62, bounds.Y + bounds.Height * y / 62,
		Math.Max(1, bounds.Width * w / 62), Math.Max(1, bounds.Height * h / 62));

	private void DrawSelectedItemAction()
	{
		if (MobileShop) { DrawShopSellAction(); return; }
		if (selectedSlot < 0 || selectedSlot >= 50) return;
		Item item = Main.LocalPlayer.inventory[selectedSlot];
		bool rightClick = ItemLoader.CanRightClick(item);
		bool equip = item.accessory || item.headSlot >= 0 || item.bodySlot >= 0 || item.legSlot >= 0
			|| item.mountType != MountID.None || (item.shoot > ProjectileID.None && Main.projHook[item.shoot]);
		Rectangle r = layout.SelectedAction;
		InventoryButtonSurface(r, "SlotPurple", item.IsAir ? Color.White * .3f : Color.White * .86f, !item.IsAir);
		DrawElement(layout.SelectedAction, item.IsAir ? Color.White * .3f : Color.White, "SlotPurple");
		Rectangle icon = ActionInset(r, 10, 4, 42, 42);
		SetSlotScale(icon);
		MobileItemDrawing.DrawSlot(Main.spriteBatch, ref item, 14, icon.TopLeft());
		Text(rightClick ? T("OpenUse") : equip ? T("Equip") : T("Use"), ActionInset(r, 0, 42, 62, 20), rightClick ? .65f : .8f);
		if (item.IsAir || !Click(r)) return;
		if (rightClick) { MobileJoystickInput.UseRightClickItem(Main.LocalPlayer, selectedSlot); Recipe.FindRecipes(); }
		else if (equip) { ItemSlot.SwapEquip(Main.LocalPlayer.inventory, 0, selectedSlot); Recipe.FindRecipes(); }
		else { Main.LocalPlayer.selectedItem = selectedSlot; pendingSelectedUse = true; }
	}

	private void DrawInventoryGesture(bool fresh)
	{
		if (splitSource.HasValue) {
			InventoryFrame(SplitPanel, "Tool", Color.White);
			DrawSplitPreview(layout.SplitInput, splitStack - splitAmount);
			DrawSplitPreview(layout.SplitOutput, splitAmount);
			if (!DrawElement(layout.SplitTrack, Color.White, "SliderTrack")) InventorySurface(SplitTrack, "SliderTrack", Color.White);
			Rectangle thumb = new(0, 0, Math.Max(1, SplitTrack.Height * 3 / 2), SplitTrack.Height * 2);
			thumb.X = SplitTrack.X + (int)(SplitTrack.Width * splitAmount / (float)splitStack) - thumb.Width / 2;
			thumb.Y = SplitTrack.Center.Y - thumb.Height / 2;
			InventorySurface(thumb, "SliderKnob", Color.White);
		}
		CommitPendingMagicStorageDragOut(fresh);
		if (!dragSource.HasValue) return;
		if (!fresh || !pointerReleased) return;
		Vector2 dropPosition = pointerReleasePosition;
		// Slot drawing can start a drag after BeginInventoryGestureFrame in the same frame as release.
		UpdateDragDistance(dropPosition);
		Point dropPoint = dropPosition.ToPoint();
		if (TryTransferToFisher(dropPosition)) return;
		var held = dragSource.Value;
		if (splitSource.HasValue && !dragging && SplitOutput.Contains(dropPoint) && Main.mouseItem.IsAir) {
			InventoryGestureSlot source = splitSource.Value;
			Main.mouseItem = ItemLoader.TransferWithLimit(source.Item, splitAmount);
			splitSource = null;
			CloseRecipeDetails();
			Recipe.FindRecipes();
		}
        // A tap inspects immediately. Only a second short tap on the same item picks it up.
        if (!dragging && dragAmount == 0 && !splitSource.HasValue && Main.mouseItem.IsAir) {
            bool shortTap = InventoryUiTick - dragStartedAt < InspectHoldTicks;
            long now = Environment.TickCount64;
            bool sameItem = lastTappedSlot is { } previous && held.SameSlot(previous)
                && previous.Context == held.Context && ReferenceEquals(lastTappedItem, held.Item);
            bool doubleTap = shortTap && sameItem && now - lastItemTapMs <= 300;
            lastTappedSlot = null;
            lastTappedItem = null;
            foreach (var slot in gestureSlots) {
                if (slot.Locked || !held.SameSlot(slot) || !slot.Bounds.Contains(dropPoint)
                    || MobileExternalUiSystem.BlocksInventory(dropPosition)) continue;
                if (doubleTap) {
                    CloseRecipeDetails();
                    ClickCursorSlot(slot, dropPosition);
                } else {
                    OpenItemDetails(slot);
                    if (shortTap) {
                        lastTappedSlot = slot;
                        lastTappedItem = slot.Item;
                        lastItemTapMs = now;
                    }
                }
                break;
            }
        }

		if (dragging && !(splitSource.HasValue && SplitPanel.Contains(dropPoint))) {
			var source = dragSource.Value;
			if (MobileCalamityUiSystem.TryUseMachineSlot(dropPosition, source.Item, dragAmount,
				!source.Locked && ReferenceEquals(source.Items, Main.LocalPlayer.inventory))) {
				dragSource = splitSource = null;
				dragging = false;
				CloseRecipeDetails();
				return;
			}
			if (TryTransferToMagicStorage(dropPosition)) {
				dragSource = splitSource = null;
				dragging = false;
				CloseRecipeDetails();
				return;
			}
			if (MobileExternalUiSystem.TryImproveSearch(dropPosition, source.Item)
				|| MobileExternalUiSystem.TryQueryItem(dropPosition, source.Item)) {
				dragSource = null; dragging = false;
				CloseRecipeDetails();
				return;
			}
			// An unknown foreign panel is never an instruction to discard a stack.
			if (MobileExternalUiSystem.BlocksInventory(dropPosition)) { dragSource = null; dragging = false; return; }
			if (TryTrashDrop(dropPoint, dragSource.Value)) {
				dragSource = null; dragging = false;
				return;
			}
			if (MobileShop && layout.ShopArea.Contains(dropPoint)) {
				SellInventoryItem(dragSource.Value, dragAmount);
				dragSource = null; dragging = false;
				return;
			}
			bool overSlot = false;
			foreach (var target in gestureSlots) {
				if (target.Bounds.Contains(dropPoint)) {
					overSlot = true;
					if (!target.Locked) CommitInventoryDrag(target);
					break;
				}
			}
			if (!overSlot) {
				if (MobileShop && IsShopDropTarget(dropPoint)) SellInventoryItem(dragSource.Value, dragAmount);
				else if (IsWorldDropPosition(dropPosition)) DropInventoryItem(dragSource.Value, dragAmount);
			}
		}
		dragSource = null;
		dragging = false;
	}

	private void ClickCursorSlot(InventoryGestureSlot slot, Vector2 position)
	{
		NativeTouchClick(() => ItemSlot.LeftClick(slot.Items, slot.Context, slot.Index));
		ConsumeNativeClick();
		CloseRecipeDetails();
		touchCursorItem = touchInput && !MobileTrackpad.Enabled ? Main.mouseItem : null;
		touchCursorPosition = position;
	}

	private bool HasTouchCursorPreview => !MobileTrackpad.Enabled && !Main.mouseItem.IsAir
		&& ReferenceEquals(touchCursorItem, Main.mouseItem);

	private static void FilterTouchCarriedIcon(ILContext il)
	{
		var cursor = new ILCursor(il);
		if (!cursor.TryGotoNext(i => i.MatchLdsfld<Main>(nameof(Main.spriteBatch)),
			i => i.MatchLdsflda<Main>(nameof(Main.mouseItem)), i => i.MatchLdcI4(21))) return;
		var argsStart = cursor.Next;
		if (!cursor.TryGotoNext(MoveType.After, i => i.MatchCall(typeof(ItemSlot), nameof(ItemSlot.Draw)))) return;
		var afterIcon = cursor.MarkLabel();
		cursor.Goto(argsStart, MoveType.Before);
		// Bypass only the duplicate sprite. Vanilla still updates cursor state and restores inventoryScale.
		cursor.EmitDelegate<Func<bool>>(() => Active && Instance.HasTouchCursorPreview);
		cursor.Emit(OpCodes.Brtrue, afterIcon);
	}

	private bool IsHighlightedDropSlot(InventoryGestureSlot slot)
	{
		if (slot.Locked || editorRendering || toolsBlockFrame) return false;
		if (magicDragging && magicDragPreview is { IsAir: false })
			return slot.Bounds.Contains(magicDragPos.ToPoint()) && !MobileExternalUiSystem.BlocksInventory(magicDragPos)
				&& slot.Accepts(magicDragPreview);
		if (!dragging || dragSource is not { } source || !slot.Bounds.Contains(pointer.ToPoint())
			|| MobileExternalUiSystem.BlocksInventory(pointer) || source.SameSlot(slot)) return false;
		Point point = pointer.ToPoint();
		if (splitSource.HasValue && SplitPanel.Contains(point) || TrashPanelVisible && TrashPanelBounds.Contains(point)
			|| MobileShop && layout.ShopArea.Contains(point)) return false;
		return slot.Accepts(source.Item) && (slot.Item.IsAir || slot.Item.type == source.Item.type
			|| !source.Locked && source.Accepts(slot.Item));
	}

	private void DrawInventoryDragPreview()
	{
		bool previewDrag = dragging && dragSource.HasValue && dragItem != null && !dragItem.IsAir;
		bool previewMagicOut = !previewDrag && magicDragging && magicDragPreview != null && !magicDragPreview.IsAir;
		Item preview;
		Vector2 position;
		if (previewDrag) {
			Rectangle queryBounds = MobileExternalUiSystem.ImproveSearchBounds(pointer);
			if (queryBounds.IsEmpty) queryBounds = MobileExternalUiSystem.QueryDropBounds(pointer);
			if (queryBounds.IsEmpty) queryBounds = MobileExternalUiSystem.MagicStorageDropBounds(pointer);
			if (!queryBounds.IsEmpty) Border(queryBounds, Color.Gold);
			else DrawTrashDropPreview();
			preview = dragItem;
			position = pointer;
		}
		else if (previewMagicOut) {
			preview = magicDragPreview;
			position = magicDragPos;
		}
		else {
			if (!HasTouchCursorPreview) return;
			preview = Main.mouseItem;
			position = touchCursorPosition;
		}
		Rectangle r = layout.At(0, 0, 48, 48);
		r.X = (int)position.X - r.Width / 2;
		r.Y = (int)position.Y - ((previewDrag || previewMagicOut) ? r.Height / 2 : r.Height);
		if (previewMagicOut || previewDrag && touchInput) {
			// Keep the touched cell visible. Move only the sprite, never the drop point.
			r.X += position.X < layout.SafeViewport.Center.X ? r.Width : -r.Width;
			r.Y += r.Height / 2;
			r.X = Math.Clamp(r.X, layout.SafeViewport.Left, Math.Max(layout.SafeViewport.Left, layout.SafeViewport.Right - r.Width));
			r.Y = Math.Clamp(r.Y, layout.SafeViewport.Top, Math.Max(layout.SafeViewport.Top, layout.SafeViewport.Bottom - r.Height));
		}
		float previousScale = Main.inventoryScale;
		int savedStack = preview.stack;
		try {
			if (previewDrag && dragAmount > 0) preview.stack = dragAmount;
			SetSlotScale(r);
			MobileItemDrawing.DrawSlot(Main.spriteBatch, ref preview, ItemSlot.Context.ChatItem, r.TopLeft());
		}
		finally {
			preview.stack = savedStack;
			Main.inventoryScale = previousScale;
		}
	}

	private bool IsWorldDropPosition(Vector2 position)
	{
		if (position.X < 0 || position.Y < 0 || position.X >= layout.Width || position.Y >= layout.Height
			|| Main.mapFullscreen || HitArea(position) || MobileChatSystem.BlocksControl(position)) return false;
		Vector2 normalized = position / new Vector2(layout.Width, layout.Height);
		if (MobileKeyboardButton.Hit(normalized) || MobilePerformanceHud.CanGrab && MobilePerformanceHud.Drag.Hit(normalized)) return false;
		if (MobileJoystickInput.EnabledThisFrame) {
			var controls = MobileJoystickInput.Layout;
			foreach (var button in controls.Buttons)
				if (MobileJoystickInput.ShowOnInventoryOverlay(button) && button.Contains(position)) return false;
			foreach (var stick in controls.Sticks)
				if (MobileJoystickInput.IsStickAvailable(stick)
					&& Vector2.DistanceSquared(position, stick.Center) <= stick.Radius * stick.Radius) return false;
		}
		return true;
	}

	// Use Terraria's drop routine to retain mod data, animation and multiplayer sync.
	private void DropInventoryItem(InventoryGestureSlot source, int amount = 0)
	{
		if (source.Locked || !ReferenceEquals(source.Items, Main.LocalPlayer.inventory) || source.Index >= 58 || source.Item.IsAir
			|| source.Item.favorited || !Main.mouseItem.IsAir || !ReferenceEquals(source.Item, dragItem)
			|| source.Item.stack != dragStack || source.Item.type != dragType || source.Item.prefix != dragPrefix
			|| amount < 0 || amount > source.Item.stack) return;
		// The native drop handles active item animations and transfers ownership of the dropped instance.
		if (amount > 0 && amount < source.Item.stack) {
			Item part = ItemLoader.TransferWithLimit(source.Item, amount);
			Main.LocalPlayer.DropSelectedItem(source.Index, ref part);
		}
		else Main.LocalPlayer.DropSelectedItem(source.Index, ref source.Items[source.Index]);
		splitSource = null;
		CloseRecipeDetails();
	}

	private void DrawSplitPreview(InventoryElement element, int amount)
	{
		Rectangle r = element;
		Item preview = splitItem;
		int savedStack = preview.stack;
		try {
			preview.stack = amount;
			SetSlotScale(r);
			if (!DrawElement(element, Color.White * .86f, "Slot")) InventorySurface(r, "Slot", Color.White * .86f);
			MobileItemDrawing.DrawSlot(Main.spriteBatch, ref preview, 14, r.TopLeft());
		}
		finally { preview.stack = savedStack; }
	}

	private void CommitInventoryDrag(InventoryGestureSlot target)
	{
		var source = dragSource.Value;
		if (source.SameSlot(target) || !Main.mouseItem.IsAir || Main.LocalPlayer.itemAnimation != 0 || Main.LocalPlayer.itemTime != 0) return;
		if (!target.Accepts(source.Item)) return;
		// A swap also needs to fit back into its source equipment/ammo slot.
		if (!target.Item.IsAir && target.Item.type != source.Item.type
			&& (source.Locked || !source.Accepts(target.Item))) return;
		int oldMouseX = Main.mouseX, oldMouseY = Main.mouseY;
		bool oldLeft = Main.mouseLeft, oldRelease = Main.mouseLeftRelease;
		int oldOverride = Main.cursorOverride;
		try {
			Main.mouseX = Main.mouseY = -1;
			Main.mouseLeft = Main.mouseLeftRelease = true;
			Main.cursorOverride = 0;
			if (dragAmount > 0) Main.mouseItem = ItemLoader.TransferWithLimit(source.Item, dragAmount);
			else ItemSlot.LeftClick(source.Items, source.Context, source.Index);
			if (Main.mouseItem.IsAir) return;
			ItemSlot.LeftClick(target.Items, target.Context, target.Index);
			if (!Main.mouseItem.IsAir) ItemSlot.LeftClick(source.Items, source.Context, source.Index);
			if (ReferenceEquals(target.Items, Main.LocalPlayer.inventory) && target.Index < 50) {
				selectedSlot = target.Index;
				Main.LocalPlayer.selectedItem = target.Index;
			}
			splitSource = null;
			Recipe.FindRecipes();
		}
		finally {
			Main.mouseX = oldMouseX; Main.mouseY = oldMouseY;
			Main.mouseLeft = oldLeft; Main.mouseLeftRelease = oldRelease;
			Main.cursorOverride = oldOverride;
		}
	}
}
