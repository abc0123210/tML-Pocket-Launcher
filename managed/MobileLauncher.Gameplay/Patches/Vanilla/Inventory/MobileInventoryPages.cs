using System;
using System.Collections.Generic;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Terraria;
using Terraria.Audio;
using Terraria.DataStructures;
using Terraria.GameContent;
using Terraria.ID;
using Terraria.ModLoader;
using Terraria.ModLoader.Default;
using Terraria.UI;

namespace MobileJoystick;

public partial class MobileInventorySystem
{
	private bool HousingCursorActive => leftPage == 1 && Main.instance?.mouseNPCType >= 0 && Main.mouseItem.IsAir;

	private bool IsHousingRoomPosition(Vector2 position) => HousingCursorActive && !MobileExternalUiSystem.BlocksInventory(position)
		&& IsWorldDropPosition(position);

	private static List<(int npc, int head)> HousingHeads()
	{
		var heads = new List<(int npc, int head)> { (-1, 0) };
		var types = new HashSet<int>();
		var drawnHeads = new HashSet<int>();
		for (int i = 0; i < Main.maxNPCs; i++) {
			NPC npc = Main.npc[i];
			if (!npc.active || npc.ModNPC?.TownNPCStayingHomeless == true || types.Contains(npc.type)) continue;
			int head = TownNPCProfiles.GetHeadIndexSafe(npc);
			if (head <= 0 || NPCHeadID.Sets.CannotBeDrawnInHousingUI[head] || !drawnHeads.Add(head)) continue;
			types.Add(npc.type); heads.Add((i, head));
		}
		return heads;
	}

	private void DrawHousing()
	{
		var heads = HousingHeads();
		int pages = Math.Max(1, (heads.Count + 49) / 50);
		housingPage = Math.Clamp(housingPage, 0, pages - 1);
		for (int cell = 0; cell < 50 && housingPage * 50 + cell < heads.Count; cell++) {
			var entry = heads[housingPage * 50 + cell]; var element = layout.Housing(cell); Rectangle r = element;
			bool selected = Main.instance.mouseNPCIndex == entry.npc && Main.instance.mouseNPCType >= 0;
			string material = selected ? "SlotSelected" : "Slot";
			if (!DrawElement(element, Color.White * .86f, material)) InventorySurface(r, material, Color.White * .86f);
			Texture2D head = TextureAssets.NpcHead[entry.head].Value;
			float scale = Math.Min(1f, 36f / Math.Max(head.Width, head.Height)) * (r.Width / 48f);
			Main.spriteBatch.Draw(head, r.Center.ToVector2(), null, Color.White, 0, head.Size() / 2, scale, SpriteEffects.None, 0);
			Tooltip(r, entry.npc < 0 ? Lang.inter[8].Value : Main.npc[entry.npc].FullName);
			if (!Main.mouseItem.IsAir || !Click(r)) continue;
			if (entry.npc < 0) Main.instance.SetMouseNPC_ToHousingQuery();
			else Main.instance.SetMouseNPC(entry.npc, Main.npc[entry.npc].type);
		}
		if (pages > 1) {
			if (TextButton(layout.HousingPrevious, "<")) housingPage = Math.Max(0, housingPage - 1);
			Text($"{housingPage + 1}/{pages}", layout.Apply(MobileInterfaceRegion.Housing, layout.LeftActionDefault(3)), .65f);
			if (TextButton(layout.HousingNext, ">")) housingPage = Math.Min(pages - 1, housingPage + 1);
		}
		Text(T("SelectAHeadThenClickARoom"), layout.Within(MobileInterfaceRegion.Housing, 58, 314, 490, 32), .7f);
		HandleHousingRoomPress();
	}

	private void HandleHousingRoomPress()
	{
		if (used || !pointerPressed || !IsHousingRoomPosition(pointer)) return;
		used = true;
		ConsumeNativeClick();
		Point tile = MobileWorldInteraction.ToWorld(pointer).ToTileCoordinates();
		if (!WorldGen.InWorld(tile.X, tile.Y, 1)) return;
		int index = Main.instance.mouseNPCIndex;
		if (index >= 0 && (!Main.npc[index].active || Main.npc[index].type != Main.instance.mouseNPCType)) {
			Main.instance.SetMouseNPC_ToHousingQuery();
			return;
		}
		if (!WorldGen.MoveTownNPC(tile.X, tile.Y, index)) return;
		if (index < 0) Main.NewText(Lang.inter[39].Value, 255, 240, 20);
		else {
			Main.instance.SetMouseNPC(-1, -1);
			WorldGen.moveRoom(tile.X, tile.Y, index);
			SoundEngine.PlaySound(SoundID.MenuTick);
		}
	}

	private void DrawPvp()
	{
		Player p = Main.LocalPlayer; Rectangle hostile = layout.PvpToggle;
		Texture2D pvp = TextureAssets.Pvp[0].Value;
		Rectangle frame = pvp.Frame(4, 6, (p.hostile ? 2 : 0) + (Hover(hostile) && Main.teamCooldown == 0 ? 1 : 0), p.team);
		frame.Width -= 2; frame.Height--;
		if (!DrawElement(layout.PvpToggle, Color.White, "Pvp")) Main.spriteBatch.Draw(pvp, hostile, frame, Color.White);
		Tooltip(hostile, T("TogglePvP"));
		if (Click(hostile) && Main.teamCooldown == 0) {
			Main.teamCooldown = Main.teamCooldownLen; p.hostile = !p.hostile;
			NetMessage.SendData(MessageID.TogglePVP, -1, -1, null, Main.myPlayer);
		}
		for (int i = 0; i < 6; i++) {
			Rectangle r = layout.Team(i);
			Texture2D teams = TextureAssets.Pvp[1].Value; Rectangle teamFrame = teams.Frame(6, 1, i, 0); teamFrame.Width -= 2;
			if (p.team == i || Hover(r)) Main.spriteBatch.Draw(TextureAssets.Pvp[2].Value, r, Color.White);
			if (!DrawElement(layout.Team(i), Color.White, "Pvp")) Main.spriteBatch.Draw(teams, r, teamFrame, Color.White);
			Tooltip(r, T("Team") + " " + i);
			if (!Click(r) || Main.teamCooldown != 0 || p.team == i) continue;
			if (!p.TeamChangeAllowed()) Main.NewText(Lang.misc[84].Value, 255, 240, 20);
			else { Main.teamCooldown = Main.teamCooldownLen; p.team = i; NetMessage.SendData(MessageID.PlayerTeam, -1, -1, null, Main.myPlayer); }
		}
	}

	private static List<int> VisibleModSlots(ModAccessorySlotPlayer player, AccessorySlotLoader loader)
	{
		var slots = new List<int>();
		for (int i = 0; i < player.SlotCount; i++)
			if (!loader.IsHidden(i) && (loader.ModdedIsItemSlotUnlockedAndUsable(i, Main.LocalPlayer) || loader.ModdedCanSlotBeShown(i))) slots.Add(i);
		return slots;
	}

	private void DrawEquipment()
	{
		Player p = Main.LocalPlayer;
		DrawLoadoutButton();
		var modPlayer = p.GetModPlayer<ModAccessorySlotPlayer>();
		var loader = LoaderManager.Get<AccessorySlotLoader>();
		var slots = VisibleModSlots(modPlayer, loader);
		int pages = 1 + (slots.Count + 9) / 10;
		equipmentPage = Math.Clamp(equipmentPage, 0, pages - 1);
		if (pages > 1 && IconButton(layout.ModEquipmentButton, "Grid", T("ExtraSlotsPrefix") + $"{equipmentPage + 1}/{pages}", equipmentPage > 0)) equipmentPage = (equipmentPage + 1) % pages;
		if (equipmentPage > 0) { DrawModEquipment(slots, loader, modPlayer); return; }
		for (int i = 0; i < 8; i++) DrawArmorRow(i);
		if (p.CanDemonHeartAccessoryBeShown()) DrawArmorRow(8);
		if (p.CanMasterModeAccessoryBeShown()) DrawArmorRow(9);
		for (int i = 0; i < 5; i++) {
			int context = i switch { 0 => 19, 1 => 20, 2 => 18, 3 => 17, _ => 16 }; var r = layout.MiscEquipment(i);
			if (i < 2) DrawSlotVisibility(r, context, i);
			if (i == 2 && p.unlockedSuperCart) Visibility(r, !p.enabledSuperCart, () => { p.enabledSuperCart = !p.enabledSuperCart; SyncAppearance(); });
			Slot(p.miscEquips, context, i, r); Slot(p.miscDyes, 33, i, layout.MiscEquipment(i, dye: true));
		}
	}

	private void DrawArmorRow(int slot)
	{
		Player p = Main.LocalPlayer; bool locked = !p.IsItemSlotUnlockedAndUsable(slot); var functional = layout.Armor(slot, 0);
		if (slot >= 3) DrawSlotVisibility(functional, ItemSlot.Context.EquipAccessory, slot);
		Slot(p.armor, slot < 3 ? 8 : 10, slot, functional, locked);
		Slot(p.armor, slot < 3 ? 9 : 11, slot + 10, layout.Armor(slot, 1), locked);
		Slot(p.dye, 12, slot, layout.Armor(slot, 2), locked);
	}

	private void DrawModEquipment(List<int> slots, AccessorySlotLoader loader, ModAccessorySlotPlayer player)
	{
		if (!MobileInventoryNative.CanDrawModSlots) {
			Text(T("ModdedEquipmentExtensionsAreUnavailable"), layout.Apply(MobileInterfaceRegion.Equipment, layout.Right(54, 204, 250, 44)), .7f);
			return;
		}
		var (accessories, dyes) = MobileInventoryNative.GetModSlotItems(player);
		for (int cell = 0; cell < 10; cell++) {
			int index = (equipmentPage - 1) * 10 + cell; if (index >= slots.Count) break;
			int slot = slots[index], column = cell / 5 * 4, row = cell % 5; ModAccessorySlot definition = loader.Get(slot);
			for (int kind = 0; kind < 3; kind++) {
				if (kind == 0 && !definition.DrawFunctionalSlot || kind == 1 && !definition.DrawVanitySlot || kind == 2 && !definition.DrawDyeSlot) continue;
				var element = layout.Gear(column + 2 - kind, row); Rectangle r = element; SetSlotScale(r);
				if (kind == 0) DrawSlotVisibility(r, ItemSlot.Context.ModdedAccessorySlot, slot);
				bool enabled = kind == 2 ? definition.IsEnabled() : loader.ModdedIsSpecificItemSlotUnlockedAndUsable(slot, Main.LocalPlayer, kind == 1);
				Color back = Main.inventoryBack; if (!enabled) Main.inventoryBack = new Color(80, 80, 80, 80);
				Item[] items = kind == 2 ? dyes : accessories;
				int itemIndex = kind == 1 ? slot + player.SlotCount : slot;
				int context = ItemSlot.Context.ModdedAccessorySlot - kind;
				var gestureSlot = new InventoryGestureSlot(items, context, itemIndex, r, !enabled);
				gestureSlots.Add(gestureSlot);
				bool hover = Hover(r);
				bool selecting = hover && !used && pointerPressed && !splitSource.HasValue && !UseNativeInventoryClick;
				if (selecting) {
					SelectEquipment(gestureSlot);
					if (enabled) BeginInventoryDrag(gestureSlot);
					if (!gestureSlot.Item.IsAir) OpenItemDetails(gestureSlot);
				}
				bool tracking = selecting || dragSource is InventoryGestureSlot source && source.SameSlot(gestureSlot);
				bool left = Main.mouseLeft;
				if (tracking) Main.mouseLeft = false;
				try {
					using var state = new MobileItemDrawing(Main.spriteBatch);
					MobileInventoryNative.DrawModSlot(loader, items, context, itemIndex, r.Location, enabled, used || !hover || dragging);
				}
				finally { Main.mouseLeft = left; }
				Main.inventoryBack = back;
				if (DrawElement(element, enabled ? Color.White : Color.White * .4f, "Equipment") && !items[itemIndex].IsAir)
					MobileItemDrawing.DrawSlot(Main.spriteBatch, ref items[itemIndex], ItemSlot.Context.ChatItem, r.TopLeft());
				if (IsHighlightedDropSlot(gestureSlot)) Border(r, Color.Yellow);
				if (hover) used = true;
			}
		}
	}

	private void NativeTouchClick(Action action)
	{
		int oldMouseX = Main.mouseX, oldMouseY = Main.mouseY;
		bool oldLeft = Main.mouseLeft;
		bool oldRelease = Main.mouseLeftRelease;
		bool oldRight = Main.mouseRight;
		bool oldRightRelease = Main.mouseRightRelease;
		try {
			// Move mouse offscreen so foreign UI ItemSlot detours (e.g. MagicStorage's
			// ItemSlotDetours.PreventActions) don't swallow programmatic slot clicks.
			Main.mouseX = Main.mouseY = -1;
			Main.mouseLeft = true;
			Main.mouseLeftRelease = true;
			Main.mouseRight = Main.mouseRightRelease = false;
			action();
		}
		finally {
			Main.mouseX = oldMouseX;
			Main.mouseY = oldMouseY;
			Main.mouseLeft = oldLeft;
			Main.mouseLeftRelease = oldRelease;
			Main.mouseRight = oldRight;
			Main.mouseRightRelease = oldRightRelease;
		}
	}

	private readonly List<(Rectangle bounds, bool hidden)> visibilityTicks = new();
	private void Visibility(Rectangle slot, bool hidden, Action toggle)
	{
		int size = Math.Max(1, slot.Width / 3);
		Rectangle r = new(slot.Right - size, slot.Top, size, size);
		visibilityTicks.Add((r, hidden)); Tooltip(r, hidden ? T("Show") : T("Hide")); if (Click(r)) toggle();
	}
	private static void SyncAppearance() { if (Main.netMode == NetmodeID.MultiplayerClient) NetMessage.SendData(MessageID.SyncPlayer, -1, -1, null, Main.myPlayer); }
	private static void Border(Rectangle r, Color color)
	{
		Texture2D pixel = TextureAssets.MagicPixel.Value;
		Main.spriteBatch.Draw(pixel, new Rectangle(r.X, r.Y, r.Width, 2), color); Main.spriteBatch.Draw(pixel, new Rectangle(r.X, r.Bottom - 2, r.Width, 2), color);
		Main.spriteBatch.Draw(pixel, new Rectangle(r.X, r.Y, 2, r.Height), color); Main.spriteBatch.Draw(pixel, new Rectangle(r.Right - 2, r.Y, 2, r.Height), color);
	}

	private static string GetWorldChestName(Chest chest)
	{
		if (!string.IsNullOrWhiteSpace(chest.name)) return chest.name;
		if (!WorldGen.InWorld(chest.x, chest.y)) return T("Chest");
		Tile tile = Main.tile[chest.x, chest.y];
		ushort type = tile.TileType;
		int frame = tile.TileFrameX;
		if (!tile.HasTile || frame < 0) return T("Chest");
		if (type == TileID.Containers && frame / 36 < Lang.chestType.Length) return Lang.chestType[frame / 36].Value;
		if (type == TileID.Containers2 && frame / 36 == 4) return Lang.GetItemNameValue(3988);
		if (type == TileID.Containers2 && frame / 36 < Lang.chestType2.Length) return Lang.chestType2[frame / 36].Value;
		if (type == TileID.Dressers && frame / 54 < Lang.dresserType.Length) return Lang.dresserType[frame / 54].Value;
		if (TileID.Sets.BasicChest[type] || TileID.Sets.BasicDresser[type])
			return TileLoader.DefaultContainerName(type, tile.TileFrameX, tile.TileFrameY);
		return T("Chest");
	}

	private void DrawContainer()
	{
		Player p = Main.LocalPlayer;
		if (p.chest < -5 || p.chest == -1 || p.chest >= Main.chest.Length || p.chest >= 0 && Main.chest[p.chest] == null) return;
		ChestUI.GetContainerUsageInfo(out _, out Item[] items);
		if (items == null) return;
		int context = p.chest >= 0 ? ItemSlot.Context.ChestItem : p.chest == -5 ? ItemSlot.Context.VoidItem : ItemSlot.Context.BankItem;
		for (int i = 0; i < Math.Min(40, items.Length); i++) {
			Slot(items, context, i, layout.Container(i), hitBounds: layout.ContainerHit(i));
		}
		string name = p.chest >= 0 ? GetWorldChestName(Main.chest[p.chest]) : p.chest switch { -2 => Lang.inter[32].Value, -3 => Lang.inter[33].Value, -4 => Lang.GetItemNameValue(3813), _ => Lang.GetItemNameValue(4076) };
		Text(string.IsNullOrWhiteSpace(name) ? T("Chest") : name, layout.ContainerName, .8f);
		string[] icons = { "Loot", "Deposit", "QuickStack", "Restock", "Sort" };
		string[] hints = { T("LootAll"), T("DepositAll"), T("QuickStack"), T("Restock"), T("SortContainer") };
		for (int i = 0; i < icons.Length; i++) {
			if (!IconButton(layout.ContainerAction(i), icons[i], hints[i])) continue;
			switch (i) { case 0: ChestUI.LootAll(); break; case 1: ChestUI.DepositAll(ContainerTransferContext.FromUnknown(p)); break; case 2: ChestUI.QuickStack(ContainerTransferContext.FromUnknown(p)); break; case 3: ChestUI.Restock(); break; case 4: ItemSorting.SortChest(); break; }
			Recipe.FindRecipes();
		}
		if (p.chest >= 0 && TextButton(layout.ContainerOption, T("Rename"))) ChestUI.RenameChest();
		if (p.chest == -5 && TextButton(layout.ContainerOption, T("Vacuum"), p.IsVoidVaultEnabled)) p.IsVoidVaultEnabled = !p.IsVoidVaultEnabled;
		if (TextButton(layout.ContainerClose, "×")) { p.chest = -1; Recipe.FindRecipes(); }
	}
}
