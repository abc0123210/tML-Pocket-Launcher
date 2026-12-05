using System;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Terraria;
using Terraria.GameContent;
using Terraria.ID;
using Terraria.ModLoader;
using Terraria.UI;

namespace MobileJoystick;

public partial class MobileInventorySystem
{
	internal static void DrawTextureSample(SpriteBatch batch, string key, Rectangle bounds)
		=> Instance.DrawGlyph(batch, key, bounds, Color.White, .76f);

	private static MobileInterfaceLayoutProfile TextureProfile =>
		(Main.ingameOptionsWindow ? MobileMenuSystem.InterfaceLayoutDraft : null) ?? MobileJoystickConfig.Instance?.InterfaceLayout;

	private static bool DrawMaterialOverride(SpriteBatch batch, string key, Rectangle bounds, Color tint, float fit = 1f)
		=> key != null && TextureProfile?.InventoryTextures?.TryGetValue(key, out var png) == true
			&& CustomControlTextures.Draw(batch, png, bounds.Center.ToVector2(), bounds.Size() * fit, tint, stretch: fit == 1f);

	private void InventoryGlyph(string name, Rectangle bounds, Color color, float fraction = .82f)
		=> DrawGlyph(Main.spriteBatch, name, bounds, color, fraction);

	private void DrawGlyph(SpriteBatch batch, string key, Rectangle bounds, Color tint, float fit)
	{
		bool hidden = key == "VisibilityOff";
		if (DrawMaterialOverride(batch, key, bounds, tint, fit)) {
			if (hidden) DrawVisibilitySlash(batch, bounds, tint, fit);
			return;
		}
		if (hidden) key = "VisibilityOn";
		if (key is "Category1" or "Category3") {
			int type = key == "Category1" ? ItemID.WoodenChair : ItemID.RegenerationPotion;
			MobileJoystickSystem.DrawItemIcon(batch, ContentSamples.ItemsByType[type], bounds.Center.ToVector2(), Math.Min(bounds.Width, bounds.Height) * fit, tint);
			return;
		}
		Texture2D icon = key == "Defense" ? NativeDefenseShield : OriginalTexture(key);
		if (icon == null) return;
		float scale = Math.Min(bounds.Width, bounds.Height) * fit / Math.Max(icon.Width, icon.Height);
		batch.Draw(icon, bounds.Center.ToVector2(), null, tint, 0f, icon.Size() * .5f, scale, SpriteEffects.None, 0f);
		if (hidden) DrawVisibilitySlash(batch, bounds, tint, fit);
	}

	private static void DrawVisibilitySlash(SpriteBatch batch, Rectangle bounds, Color tint, float fit)
	{
		float size = Math.Min(bounds.Width, bounds.Height) * fit;
		float thickness = Math.Max(1f, size * .095f);
		Vector2 center = bounds.Center.ToVector2();
		Texture2D pixel = TextureAssets.MagicPixel.Value;
		Rectangle source = new(0, 0, 1, 1);
		Vector2 origin = new(.5f, .5f);
		batch.Draw(pixel, center, source, new Color(66, 16, 23) * (tint.A / 255f), -MathHelper.PiOver4,
			origin, new Vector2(size * .95f, thickness + 1f), SpriteEffects.None, 0f);
		batch.Draw(pixel, center, source, new Color(242, 53, 64) * (tint.A / 255f), -MathHelper.PiOver4,
			origin, new Vector2(size * .9f, thickness), SpriteEffects.None, 0f);
	}

	private void InventorySurface(Rectangle bounds, string material, Color color)
	{
		RecordHitArea(bounds);
		DrawSurface(Main.spriteBatch, bounds, material, color);
	}

	private void DrawSurface(SpriteBatch batch, Rectangle bounds, string material, Color tint)
	{
		if (DrawMaterialOverride(batch, material, bounds, tint)) return;
		Texture2D texture = OriginalTexture(material);
		if (texture != null) batch.Draw(texture, bounds, tint);
		else if (material == "ToolOutline") Border(bounds, tint);
		else batch.Draw(material is "SlotSelected" or "SlotFavoriteSelected" or "ToolSelected" or "TabSelected"
			? TextureAssets.InventoryBack14.Value : TextureAssets.InventoryBack.Value, bounds, tint);
	}

	private void InventoryFrame(Rectangle bounds, string material, Color color)
	{
		RecordHitArea(bounds);
		if (DrawMaterialOverride(Main.spriteBatch, material, bounds, color)) return;
		MobileMenuFrame.Draw(Main.spriteBatch, OriginalTexture(material) ?? TextureAssets.InventoryBack.Value, bounds, color, layout.Scale, 6);
	}

	private void InventoryButtonSurface(Rectangle bounds, string material, Color color, bool enabled = true)
	{
		InventorySurface(bounds, material, color);
		if (enabled && pointerDown && Hover(bounds)) InventorySurface(bounds, "ToolOutline", Color.White);
	}

	internal static void DrawMobileHotbarBackground(SpriteBatch batch, Rectangle bounds, bool selected, Item item)
	{
		string material = selected ? item.favorited ? "SlotFavoriteSelected" : "SlotSelected"
			: item.favorited ? "SlotFavorite" : item.IsAir ? "Slot" : "SlotOccupied";
		Instance.DrawSurface(batch, bounds, material, selected ? Color.White : Color.White * .86f);
	}

	private bool DrawElement(InventoryElement element, Color tint, string material)
	{
		if (element.Id == null) return false;
		if (editorRendering) editorElements?.Add(new(element.Id, element.Bounds, material, element.Panel));
		else RecordHitArea(element.Bounds);
		return TextureProfile?.InventoryElementTextures?.TryGetValue(element.Id, out var png) == true
			&& CustomControlTextures.Draw(Main.spriteBatch, png, element.Bounds.Center.ToVector2(), element.Bounds.Size(), tint, stretch: true);
	}

	private void DrawPhoneSlot(Item item, int context, int index, InventoryElement element, bool locked = false, bool dragHighlight = false)
	{
		Rectangle bounds = element;
		bool selected = dragHighlight || context == ItemSlot.Context.InventoryItem && index == selectedSlot && !dragging && !magicDragging
			|| context == ItemSlot.Context.ShopItem && index == selectedShopSlot;
		string material = SlotMaterial(item, context, selected);
		bool equipment = context is 8 or 9 or 10 or 11 or 12 or 16 or 17 or 18 or 19 or 20 or 33;
		Color tint = locked ? Color.White * .22f : selected ? Color.White : Color.White * (equipment && item.IsAir ? .4f : .86f);
		if (!DrawElement(element, tint, material)) InventorySurface(bounds, material, tint);
		if (!item.IsAir) {
			SetSlotScale(bounds);
			Main.inventoryScale *= .9f;
			// ChatItem runs native item/stack drawing and mod callbacks without
			// drawing a desktop background over the original phone frame.
			MobileItemDrawing.DrawSlot(Main.spriteBatch, ref item, ItemSlot.Context.ChatItem, bounds.TopLeft() + bounds.Size() * .05f, locked ? Color.Gray : Color.White);
			return;
		}
		string placeholder = SlotPlaceholder(context, index);
		if (placeholder != null) InventoryGlyph(placeholder, bounds, Color.White * (locked ? .12f : .3f), .68f);
	}

	private static string SlotMaterial(Item item, int context, bool selected)
		=> selected ? context == ItemSlot.Context.ShopItem ? "SlotShop" : item.favorited ? "SlotFavoriteSelected" : "SlotSelected" : context switch {
			ItemSlot.Context.InventoryItem when item.favorited => "SlotFavorite",
			ItemSlot.Context.InventoryItem when item.newAndShiny && ItemSlot.Options.HighlightNewItems => "SlotNew",
			ItemSlot.Context.InventoryItem when !item.IsAir => "SlotOccupied",
			8 or 10 => Main.LocalPlayer.CurrentLoadoutIndex switch { 1 => "SlotNew", 2 => "SlotPink", _ => "SlotGreen" },
			16 or 17 or 18 or 19 or 20 => "SlotGreen",
			9 or 11 or 12 or 33 => "SlotTeal",
			3 or 4 or 32 => "SlotPurple",
			ItemSlot.Context.ShopItem => "SlotShop",
			6 => "Tool",
			_ => "Slot"
		};

	private static string SlotPlaceholder(int context, int index)
		=> context switch {
			1 => "EmptyCoin", 2 => "EmptyAmmo",
			8 or ItemSlot.Context.DisplayDollArmor => index switch { 0 => "EmptyHead", 1 => "EmptyBody", _ => "EmptyLegs" },
			ItemSlot.Context.HatRackHat => "EmptyHead",
			ItemSlot.Context.DisplayDollAccessory => "EmptyAccessory",
			ItemSlot.Context.HatRackDye or ItemSlot.Context.DisplayDollDye => "EmptyDye",
			9 => index switch { 10 => "EmptyVanityHead", 11 => "EmptyVanityBody", _ => "EmptyVanityLegs" },
			10 => "EmptyAccessory", 11 => "EmptyVanityAccessory",
			12 or 33 => "EmptyDye", 16 => "EmptyGrapple", 17 => "EmptyMount",
			18 => "EmptyMinecart", 19 => "EmptyPet", 20 => "EmptyLightPet",
			6 => "Trash", _ => null
		};

	private bool NavigationButton(InventoryElement bounds, string glyph, string hint, bool active)
	{
		InventoryButtonSurface(bounds, active ? "TabSelected" : "Slot", Color.White * .9f);
		if (!DrawElement(bounds, Color.White, glyph)) InventoryGlyph(glyph, bounds, Color.White, .72f);
		Tooltip(bounds, hint);
		return Click(bounds);
	}

	private void DrawCraftCategoryGlyph(int category, Rectangle bounds, Color color)
		=> InventoryGlyph("Category" + category, bounds, color, .76f);

	// Terraria.Main.DrawDefenseCounter uses Extra_58 and the MouseText font.
	private static Texture2D NativeDefenseShield => TextureAssets.Extra[58].Value;

	private void DrawLoadoutButton()
	{
		Player player = Main.LocalPlayer;
		var bounds = layout.LoadoutButton;
		Color[] colors = { new(110, 255, 135), new(120, 185, 255), new(255, 145, 210) };
		InventoryButtonSurface(bounds, "SlotGreen", Color.White * .86f);
		if (!DrawElement(bounds, Color.White, "Loadout")) InventoryGlyph("Loadout", bounds, colors[player.CurrentLoadoutIndex], .78f);
		Tooltip(bounds, T("SwitchEquipmentLoadout") + " " + (player.CurrentLoadoutIndex + 1));
		if (Click(bounds)) player.TrySwitchingLoadout((player.CurrentLoadoutIndex + 1) % player.Loadouts.Length);
		var defense = layout.Defense;
		if (!DrawElement(defense, Color.White, "Defense")) InventoryGlyph("Defense", defense, Color.White, 1f);
		Texture2D shield = NativeDefenseShield;
		var font = FontAssets.MouseText.Value;
		string value = player.statDefense.ToString();
		float scale = Math.Min(defense.Bounds.Width, defense.Bounds.Height) / (float)Math.Max(shield.Width, shield.Height);
		Vector2 position = defense.Bounds.Center.ToVector2() - font.MeasureString(value) * (.5f * scale);
		Terraria.UI.Chat.ChatManager.DrawColorCodedStringWithShadow(Main.spriteBatch, font, value, position,
			Color.White, 0f, Vector2.Zero, new Vector2(scale), -1f, 2f);
	}
}
