using System;
using Microsoft.Xna.Framework;

namespace MobileJoystick;

internal readonly record struct InventoryElement(string Id, Rectangle Bounds, MobileInterfaceRegion? Panel = null)
{
	public static implicit operator Rectangle(InventoryElement element) => element.Bounds;
	public static implicit operator InventoryElement(Rectangle bounds) => new(null, bounds);
	public bool Contains(Point point) => Bounds.Contains(point);
}

internal readonly struct MobileInventoryLayout
{
	// The inventory is redrawn every frame. Reuse the serialized IDs when resolving its geometry and artwork.
	private static string[] IndexedIds(string prefix, int count, int start = 0)
	{
		var ids = new string[count];
		for (int i = 0; i < ids.Length; i++) ids[i] = prefix + (start + i);
		return ids;
	}

	private static readonly string[] inventoryIds = IndexedIds("Inventory", 50);
	private static readonly string[] coinAmmoIds = IndexedIds("CoinAmmo", 8, 50);
	private static readonly string[] recipeIds = IndexedIds("Recipe", 40);
	private static readonly string[] containerIds = IndexedIds("Container", 40);
	private static readonly string[] shopIds = IndexedIds("ShopSlot", 40);
	private static readonly string[] housingIds = IndexedIds("Housing", 50);
	private static readonly string[][] gearIds = Array.ConvertAll(IndexedIds("Gear", 8), column => IndexedIds(column + "_", 5));
	public readonly float Scale;
	public readonly int Width;
	public readonly int Height;
	public readonly int SideInset;
	public readonly int TopInset;
	private readonly MobileInterfaceLayoutProfile profile;
	private readonly Rectangle viewport;
	public Rectangle SafeViewport => viewport;
	public MobileInventoryLayout(int width, int height, int edgePadding = -1)
		: this(width, height, edgePadding, null)
	{
	}

	public MobileInventoryLayout(int width, int height, int edgePadding, MobileInterfaceLayoutProfile explicitProfile)
	{
		profile = explicitProfile ?? MobileJoystickConfig.Instance?.InterfaceLayout;
		viewport = new Rectangle(0, 0, width, height);
		Width = width;
		Height = height;
		float screenScale = Math.Min(width / 1280f, height / 576f);
		SideInset = (int)MathF.Ceiling(Math.Max(18, edgePadding < 0 ? MobileJoystickConfig.Instance?.EdgePadding ?? 18 : edgePadding) * screenScale);
		TopInset = Math.Max(2, (int)(4 * screenScale));
		// Layout is drawn in physical pixels. A 48-unit slot is 48px at 100% UI scale.
		// Keep room for the bag (670), a gutter (8) and the widest right panel (560).
		float widthLimit = Math.Max(1, width - 2 * SideInset) / (670f + 8f + 560f);
		// Reserve the bottom control band and a gap above its highest action button.
		float controlScale = MobileJoystickLayout.GetControlScale(MobileJoystickConfig.Instance, width, height);
		float panelHeight = Terraria.Main.InGuideCraftMenu ? 400f : 360f;
		float heightLimit = Math.Max(1, height - 2 * TopInset - 244f * controlScale) / panelHeight;
		Scale = Math.Min(MobileUiScale.Pixels(width, height), Math.Min(widthLimit, heightLimit));
	}
	public Rectangle At(float x, float y, float w = 48, float h = 48) => new(
		SideInset + (int)MathF.Round(x * Scale), TopInset + (int)MathF.Round(y * Scale),
		Math.Max(1, (int)MathF.Round(w * Scale)), Math.Max(1, (int)MathF.Round(h * Scale)));
	public Rectangle Right(float x, float y, float w = 48, float h = 48) => At((Width - 2 * SideInset) / Scale - x - w, y, w, h);
	private Rectangle ElementBounds(string id, Rectangle inherited)
	{
		if (profile?.InventoryElements?.TryGetValue(id, out var entry) != true || entry == null)
			return inherited;
		return MobileInterfaceLayoutProfile.Transform(entry, inherited, inherited, viewport, SafeViewport);
	}

	private InventoryElement Element(string id, MobileInterfaceRegion region, Rectangle defaults, MobileInterfaceRegion? panel = null)
		=> PanelElement(id, ApplyRegion(region, defaults), panel ?? ParentPanel(region));

	private InventoryElement PanelElement(string id, Rectangle inherited, MobileInterfaceRegion? panel)
	{
		Rectangle bounds = ElementBounds(id, inherited);
		return new(id, panel.HasValue ? ApplyRegion(panel.Value, bounds) : bounds, panel);
	}

	private InventoryElement ElementAt(string id, MobileInterfaceRegion region, float x, float y, float w = 48, float h = 48)
		=> Element(id, region, At(x, y, w, h));

	private InventoryElement ElementRight(string id, MobileInterfaceRegion region, float x, float y, float w = 48, float h = 48)
		=> Element(id, region, Right(x, y, w, h));

	public InventoryElement LeftTab(int index) => Element($"LeftTab{index}", MobileInterfaceRegion.InventoryActions, At(0, 50 * index, 50, 50));
	public InventoryElement RightTab(int index) => Element($"RightTab{index}", MobileInterfaceRegion.InventoryActions, RightTabDefault(index), MobileInterfaceRegion.InventoryRightPanel);
	public Rectangle RightTabDefault(int index) => Right(0, 50 * index, 50, 50);
	public InventoryElement Armor(int slot, int kind) => Gear((slot < 3 || slot >= 8 ? 5 : 2) + 2 - kind,
		slot < 3 ? slot : slot >= 8 ? slot - 5 : slot - 3);
	public InventoryElement MiscEquipment(int slot, bool dye = false) => Gear(dye ? 0 : 1, slot);
	public InventoryElement ModEquipmentButton => ElementRight("ModEquipment", MobileInterfaceRegion.Equipment, 230, 260, 44, 44);
	private Rectangle InfoPhoneLocal => ElementBounds("InfoPhone", ApplyRegion(MobileInterfaceRegion.Equipment, Right(380, 260, 44, 44)));
	public InventoryElement InfoPhone => new("InfoPhone", ApplyRegion(MobileInterfaceRegion.InventoryRightPanel, InfoPhoneLocal), MobileInterfaceRegion.InventoryRightPanel);
	public InventoryElement LoadoutButton => Element("Loadout", MobileInterfaceRegion.Equipment, Right(330, 260, 44, 44));
	public InventoryElement Defense => Element("Defense", MobileInterfaceRegion.Equipment, Right(280, 260, 44, 44));
	public InventoryElement Inventory(int slot)
	{
		Rectangle bounds = MobileJoystickConfig.Instance?.HotbarOrientation == MobileHotbarOrientation.Horizontal
			? InventoryCell(slot % 10, slot / 10)
			: InventoryDefault(slot);
		return Element(inventoryIds[slot], MobileInterfaceRegion.InventoryItems, bounds);
	}
	public Rectangle InventoryDefault(int slot) => InventoryCell(slot / 5, slot % 5);
	private Rectangle InventoryCell(int column, int row) => At(54 + column * 50, 4 + row * 50);
	// The last column of bag slots ends at x = 552, with the usual two-unit gap.
	private const int CoinColumn = 554, AmmoColumn = CoinColumn + 46, CoinAmmoSize = 44;
	private const int BagBottom = 4 + 4 * 50 + 48;
	private const int CoinAmmoTop = BagBottom - 3 * 50 - CoinAmmoSize;
	private static int CoinAmmoColumn(bool ammo) => ammo ? AmmoColumn : CoinColumn;
	private Rectangle CoinAmmoCell(bool ammo, int row)
	{
		Rectangle cell = At(CoinAmmoColumn(ammo), CoinAmmoTop, CoinAmmoSize, CoinAmmoSize);
		cell.Y = InventoryCell(9, 4).Bottom - cell.Height - (int)MathF.Round((3 - row) * 50 * Scale);
		return cell;
	}
	public InventoryElement CoinAmmo(int slot) => Element(coinAmmoIds[slot - 50], MobileInterfaceRegion.CoinAmmo,
		CoinAmmoCell(slot >= 54, (slot - 50) % 4));
	public Rectangle CoinAmmoLabel(bool ammo)
	{
		Rectangle label = CoinAmmoCell(ammo, 0);
		label.Height = Math.Max(1, (int)MathF.Round(20 * Scale));
		label.Y -= label.Height;
		return Apply(MobileInterfaceRegion.CoinAmmo, label);
	}
	public InventoryElement Gear(int column, int row) => ElementRight(gearIds[column][row], MobileInterfaceRegion.Equipment, 54 + (7 - column) * 50, 4 + row * 50);
	public InventoryElement Recipe(int index) => ElementRight(recipeIds[index], MobileInterfaceRegion.Crafting, 54 + index / 5 * 50, 4 + index % 5 * 50);
	// Both tabs use the same saved action position. The editor presents the current tab's action.
	public InventoryElement CraftAction => ElementRight("CraftAction", MobileInterfaceRegion.Crafting, 4, 260, 62, 62);
	public InventoryElement EquipmentVisibility => ElementRight("EquipmentVisibility", MobileInterfaceRegion.Equipment, 76, 260, 44, 44);
	public Rectangle CraftAt(float x, float y, float w = 48, float h = 48) => WithinRight(MobileInterfaceRegion.Crafting, x, y, w, h);
	public InventoryElement CraftFilterButton(bool expanded) => ElementRight("CraftFilter", MobileInterfaceRegion.Crafting, expanded ? 380 : 130, 260, 44, 44);
	public InventoryElement CraftSearchButton(bool expanded) => ElementRight("CraftSearch", MobileInterfaceRegion.Crafting, expanded ? 330 : 80, 260, 44, 44);
	public InventoryElement CraftCategoryButton(int index, bool expanded) => ElementRight($"CraftCategory{index}", MobileInterfaceRegion.Crafting,
		(expanded ? 404 : 154) - index % 3 * 50, 54 + index / 3 * 50, 46, 46);
	public Rectangle CraftCategoryPanel(bool expanded) => CraftAt(expanded ? 300 : 50, 50, 154, 204);
	public InventoryElement GuideClose => Element("GuideClose", MobileInterfaceRegion.Crafting, RightTabDefault(0));
	public InventoryElement GuideMode => ElementRight("GuideMode", MobileInterfaceRegion.Crafting, 76, 354, 218, 36);
	public InventoryElement CraftClearSearch(bool expanded) => ElementRight("CraftClearSearch", MobileInterfaceRegion.Crafting, expanded ? 76 : 176, 260, 44, 44);
	public InventoryElement CraftPrevious => ElementRight("CraftPrevious", MobileInterfaceRegion.Crafting, 380, 312, 44, 32);
	public InventoryElement CraftNext => ElementRight("CraftNext", MobileInterfaceRegion.Crafting, 230, 312, 44, 32);
	public Rectangle RecipeDetails(Rectangle anchor, float desiredWidth, float desiredHeight)
		// Saved layouts can put either column anywhere. The default bag edge is
		// not an available-width boundary after the user has moved the slots.
		=> ItemDetails(anchor, desiredWidth, desiredHeight);
	public Rectangle Within(MobileInterfaceRegion region, float x, float y, float w = 48, float h = 48)
		=> Apply(region, At(x, y, w, h));
	public Rectangle WithinRight(MobileInterfaceRegion region, float x, float y, float w = 48, float h = 48)
		=> Apply(region, Right(x, y, w, h));
	private const int ContainerColumns = 10, ContainerRows = 4, ContainerPitch = 50;
	private const int ContainerRight = 54, ContainerTop = 4, ContainerCellSize = 48;
	private const int ContainerGridWidth = (ContainerColumns - 1) * ContainerPitch + ContainerCellSize;
	private const int ContainerNameRight = ContainerRight + ContainerGridWidth + 4, ContainerNameWidth = 112;
	private const int ContainerActionsTop = ContainerTop + ContainerRows * ContainerPitch;
	private static int ContainerCellRight(int slot) => ContainerRight + (ContainerColumns - 1 - slot % ContainerColumns) * ContainerPitch;
	private static int ContainerCellTop(int slot) => ContainerTop + slot / ContainerColumns * ContainerPitch;
	public InventoryElement Container(int slot) => ElementRight(containerIds[slot], MobileInterfaceRegion.Container,
		ContainerCellRight(slot), ContainerCellTop(slot), ContainerCellSize, ContainerCellSize);
	public Rectangle ContainerName => WithinRight(MobileInterfaceRegion.Container, ContainerNameRight, ContainerTop, ContainerNameWidth, 32);
	public InventoryElement ContainerAction(int index) => ElementRight($"ContainerAction{index}", MobileInterfaceRegion.Container,
		ContainerRight + (index + 1) * ContainerPitch, ContainerActionsTop, 44, 44);
	public InventoryElement ContainerOption => ElementRight("ContainerOption", MobileInterfaceRegion.Container, ContainerRight + 6 * ContainerPitch, ContainerActionsTop, 90, 44);
	public InventoryElement ContainerClose => ElementRight("ContainerClose", MobileInterfaceRegion.Container, ContainerRight, ContainerActionsTop, 44, 44);
	public InventoryElement ShopClose => Element("ShopClose", MobileInterfaceRegion.Shop, RightTabDefault(0));
	public Rectangle ShopArea => PlacedBounds(MobileInterfaceRegion.Shop);
	public InventoryElement ShopSlot(int slot) => ElementRight(shopIds[slot], MobileInterfaceRegion.Shop, 54 + slot % 8 * 50, 4 + slot / 8 * 50);
	public InventoryElement ShopBuy => ElementRight("ShopBuy", MobileInterfaceRegion.Shop, 4, 260, 62, 62);
	public InventoryElement ShopSell => ElementAt("ShopSell", MobileInterfaceRegion.InventoryActions, 8, 260, 62, 62);

	// Fill the gutter between grid cells. Individually placed slots use their displayed bounds.
	public Rectangle ContainerHit(int slot)
	{
		if (profile?.InventoryElements?.ContainsKey(containerIds[slot]) == true) return Container(slot);
		int right = ContainerCellRight(slot), top = ContainerCellTop(slot);
		int halfGap = (ContainerPitch - ContainerCellSize) / 2;
		Rectangle upperLeft = Right(right, top - halfGap, ContainerCellSize + halfGap, 1);
		Rectangle lowerRight = Right(right - ContainerPitch, top - halfGap + ContainerPitch, ContainerCellSize + halfGap, 1);
		return Apply(MobileInterfaceRegion.Container, new Rectangle(upperLeft.X, upperLeft.Y,
			lowerRight.X - upperLeft.X, lowerRight.Y - upperLeft.Y));
	}
	public Rectangle ItemDetails(Rectangle anchor, float desiredWidth, float desiredHeight)
	{
		int padding = Math.Max(1, (int)(6 * Scale));
		int left = SideInset + padding, right = Width - SideInset - padding;
		int width = Math.Max(1, Math.Min((int)Math.Min(desiredWidth, 360 * Scale), right - left));
		int height = Math.Max(1, Math.Min((int)desiredHeight, Math.Min(Height - padding * 2, (int)(340 * Scale))));
		int x = anchor.Center.X < Width / 2 ? anchor.Right + padding : anchor.Left - padding - width;
		int y = Math.Clamp(anchor.Top, padding, Math.Max(padding, Height - padding - height));
		return new Rectangle(Math.Clamp(x, left, Math.Max(left, right - width)), y, width, height);
	}
	public InventoryElement LeftAction(int index) => Element($"LeftAction{index}", MobileInterfaceRegion.InventoryActions, At(26 + index * 52, 260, 44, 44));
	public InventoryElement Trash => ElementAt("Trash", MobileInterfaceRegion.InventoryActions, 512, 260, 44, 44);
	public InventoryElement SelectedAction => ElementAt("SelectedAction", MobileInterfaceRegion.InventoryActions, 8, 260, 62, 62);
	public Rectangle LeftActionDefault(int index) => At(26 + index * 52, 260, 44, 44);
	public InventoryElement InfoPanel {
		get {
			Rectangle phone = InfoPhoneLocal, safe = SafeViewport;
			int cell = Math.Max(1, Math.Min(Math.Min(phone.Width, phone.Height), Math.Min(safe.Width, safe.Height) / 3));
			int width = Math.Min(cell * 3, safe.Width);
			int height = Math.Min(cell * 3, safe.Height);
			int gap = Math.Max(1, cell / 12);
			int x = Math.Clamp(phone.Center.X - cell / 2, safe.Left, safe.Right - width);
			int y = phone.Top - gap - height;
			if (y < safe.Top) y = phone.Bottom + gap;
			return PanelElement("InfoPanel", new Rectangle(x, Math.Clamp(y, safe.Top, safe.Bottom - height), width, height), MobileInterfaceRegion.InventoryRightPanel);
		}
	}
	public Rectangle DifficultyButton => MobileCalamityUiSystem.DifficultyBounds;
	public Rectangle InventoryTools => Apply(MobileInterfaceRegion.InventoryActions, At(404, 204, 156, 52));
	public Rectangle AccessoryTool(int index) => Within(MobileInterfaceRegion.InventoryActions,
		312 - index % 2 * 254, 164 - index / 2 * 40, 248, 38);
	public InventoryElement InventoryTool(int index) => ElementAt($"InventoryTool{index}", MobileInterfaceRegion.InventoryActions, 408 + index * 50, 208, 44, 44);
	public InventoryElement Housing(int cell) => Element(housingIds[cell], MobileInterfaceRegion.Housing, InventoryDefault(cell));
	public InventoryElement HousingPrevious => Element("HousingPrevious", MobileInterfaceRegion.Housing, LeftActionDefault(2));
	public InventoryElement HousingNext => Element("HousingNext", MobileInterfaceRegion.Housing, LeftActionDefault(4));
	public InventoryElement PvpToggle => ElementAt("PvpToggle", MobileInterfaceRegion.Pvp, 62, 28, 54, 60);
	public InventoryElement Team(int index) => ElementAt($"Team{index}", MobileInterfaceRegion.Pvp, 148 + index % 3 * 56, 28 + index / 3 * 56);
	public InventoryElement ReforgeSlot => ElementRight("ReforgeSlot", MobileInterfaceRegion.Reforge, 90, 62, 62, 62);
	public InventoryElement ReforgeAction => ElementRight("ReforgeAction", MobileInterfaceRegion.Reforge, 192, 62, 128, 62);
	public InventoryElement ReforgeClose => Element("ReforgeClose", MobileInterfaceRegion.Reforge, RightTabDefault(0));
	public InventoryElement SplitInput => ElementAt("SplitInput", MobileInterfaceRegion.StackSplit, 108, 208, 44, 44);
	public InventoryElement SplitOutput => ElementAt("SplitOutput", MobileInterfaceRegion.StackSplit, 314, 208, 44, 44);
	public InventoryElement SplitTrack => ElementAt("SplitTrack", MobileInterfaceRegion.StackSplit, 162, 225, 142, 12);
	public Rectangle RightAction(int index) => ApplyRegion(MobileInterfaceRegion.InventoryRightPanel,
		ApplyRegion(MobileInterfaceRegion.InventoryActions, RightActionDefault(index)));
	public Rectangle RightActionDefault(int index) => Right(4 + index * 50, 260, 44, 44);
	public Rectangle RegionBounds(MobileInterfaceRegion region) => region switch {
		MobileInterfaceRegion.InventoryLeftPanel => At(0, 0, 670, 355),
		MobileInterfaceRegion.InventoryRightPanel => Right(0, 0, 460, 400),
		MobileInterfaceRegion.InventoryItems => At(54, 4, 498, 248),
		MobileInterfaceRegion.CoinAmmo => At(CoinColumn, CoinAmmoTop, AmmoColumn - CoinColumn + CoinAmmoSize, 194),
		MobileInterfaceRegion.InventoryActions => new Rectangle(SideInset, TopInset, Width - 2 * SideInset,
			Math.Max(1, (int)MathF.Round(355 * Scale))),
		MobileInterfaceRegion.Equipment => Right(0, 0, 460, 355),
		MobileInterfaceRegion.Housing => At(54, 4, 498, 342),
		MobileInterfaceRegion.Pvp => At(62, 28, 246, 104),
		MobileInterfaceRegion.Container => Right(ContainerRight, ContainerTop, ContainerNameRight + ContainerNameWidth - ContainerRight, ContainerActionsTop + 44 - ContainerTop),
		MobileInterfaceRegion.Shop => Right(0, 0, 452, 322),
		MobileInterfaceRegion.Reforge => Right(0, 0, 374, 186),
		MobileInterfaceRegion.StackSplit => At(104, 200, 258, 60),
		MobileInterfaceRegion.Chat or MobileInterfaceRegion.Emotes => MobileChatLayout.DefaultBounds(region, Width, Height),
		MobileInterfaceRegion.PerformanceHud => MobilePerformanceHud.DefaultBounds(Width, Height),
		MobileInterfaceRegion.Minimap => MobileJoystickLayout.DefaultMinimapBounds(MobileJoystickConfig.Instance, Width, Height),
		MobileInterfaceRegion.Life or MobileInterfaceRegion.Mana or MobileInterfaceRegion.Buffs or MobileInterfaceRegion.InfoDisplays => MobileResourceLayoutSystem.DefaultBounds(region, Width, Height),
		MobileInterfaceRegion.Crafting => Right(0, 0, 460, 400),
		_ => new Rectangle(0, 0, Width, Height)
	};

	public Rectangle PlacedBounds(MobileInterfaceRegion region) => Apply(region, RegionBounds(region));

	private static MobileInterfaceRegion? ParentPanel(MobileInterfaceRegion region) => region switch {
		MobileInterfaceRegion.InventoryItems or MobileInterfaceRegion.CoinAmmo or MobileInterfaceRegion.InventoryActions
			or MobileInterfaceRegion.Housing or MobileInterfaceRegion.Pvp or MobileInterfaceRegion.StackSplit => MobileInterfaceRegion.InventoryLeftPanel,
		MobileInterfaceRegion.Equipment or MobileInterfaceRegion.Crafting => MobileInterfaceRegion.InventoryRightPanel,
		_ => null
	};

	public Rectangle Apply(MobileInterfaceRegion region, Rectangle rectangle)
	{
		Rectangle bounds = ApplyRegion(region, rectangle);
		return ParentPanel(region) is { } panel ? ApplyRegion(panel, bounds) : bounds;
	}

	private Rectangle ApplyRegion(MobileInterfaceRegion region, Rectangle rectangle)
	{
		if (profile == null || !profile.Has(region)) return rectangle;
		return MobileInterfaceLayoutProfile.Transform(profile.Get(region), rectangle, RegionBounds(region), viewport, SafeViewport);
	}

	internal (Vector2 Center, float Scale) PanelPlacement(MobileInterfaceRegion panel)
	{
		var bounds = RegionBounds(panel);
		return profile?.Has(panel) == true
			? MobileInterfaceLayoutProfile.Placement(profile.Get(panel), bounds, viewport, SafeViewport)
			: (new Vector2(bounds.Center.X, bounds.Center.Y), 1f);
	}
}
