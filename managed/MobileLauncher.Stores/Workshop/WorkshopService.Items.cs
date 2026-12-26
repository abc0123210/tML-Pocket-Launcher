using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using SteamKit2.Internal;

namespace MobileLauncher.Stores.Workshop;

internal static partial class WorkshopService
{
    private static readonly Regex BbCodeImgRegex = new(@"\[img\](https?://[^\s\[\]""'<>]+)\[/img\]", RegexOptions.IgnoreCase | RegexOptions.Compiled);

    private static readonly HashSet<string> VersionTagSet = new(StringComparer.OrdinalIgnoreCase)
        { "1.3", "1.4.3", "1.4.4", "1.4.4-Transitive" };
    private static readonly HashSet<string> SideTagSet = new(StringComparer.OrdinalIgnoreCase)
        { "Both", "Client", "Server", "NoSync" };
    private static readonly HashSet<string> LanguageTagSet = new(StringComparer.OrdinalIgnoreCase)
    {
        "English", "German", "Italian", "French", "Spanish", "Russian", "Chinese",
        "Simplified Chinese", "Traditional Chinese", "Portuguese", "Brazilian Portuguese", "Polish", "Japanese", "Korean"
    };

    internal static JsonObject MapItem(uint appId, PublishedFileDetails item)
    {
        var tags = new JsonArray();
        var tmlVersions = new JsonArray();
        var languages = new JsonArray();
        var features = new JsonArray();
        string? modSideFromTag = null;
        foreach (var tag in item.tags ?? [])
        {
            var t = tag.tag?.Trim();
            if (string.IsNullOrWhiteSpace(t)) continue;
            tags.Add(t);
            if (VersionTagSet.Contains(t)) tmlVersions.Add(t);
            else if (LanguageTagSet.Contains(t)) languages.Add(t);
            else if (SideTagSet.Contains(t)) modSideFromTag ??= t;
            else features.Add(t);
        }
        var kvTags = new JsonObject();
        foreach (var tag in item.kvtags ?? [])
            if (!string.IsNullOrWhiteSpace(tag.key)) kvTags[tag.key] = tag.value;

        var modSide = kvTags["modside"]?.GetValue<string>() ?? modSideFromTag ?? "";

        var previews = new JsonArray();
        var seenPreviewUrls = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        if (!string.IsNullOrWhiteSpace(item.preview_url) && seenPreviewUrls.Add(item.preview_url))
        {
            previews.Add(new JsonObject
            {
                ["type"] = "image",
                ["url"] = item.preview_url,
                ["filename"] = item.title ?? "",
            });
        }
        var hasExtraImages = false;
        foreach (var p in item.previews ?? [])
        {
            if (p.preview_type == 0 && !string.IsNullOrWhiteSpace(p.url) && seenPreviewUrls.Add(p.url))
            {
                hasExtraImages = true;
                previews.Add(new JsonObject
                {
                    ["type"] = "image",
                    ["url"] = p.url,
                    ["filename"] = p.filename ?? "",
                });
            }
            else if (p.preview_type == 1 && !string.IsNullOrWhiteSpace(p.youtubevideoid))
            {
                var ytThumb = $"https://img.youtube.com/vi/{p.youtubevideoid}/hqdefault.jpg";
                if (seenPreviewUrls.Add(ytThumb))
                {
                    previews.Add(new JsonObject
                    {
                        ["type"] = "youtube",
                        ["youtubeId"] = p.youtubevideoid,
                        ["url"] = ytThumb,
                        ["filename"] = p.filename ?? "YouTube",
                    });
                }
            }
        }
        if (!hasExtraImages && !string.IsNullOrWhiteSpace(item.file_description))
        {
            foreach (Match m in BbCodeImgRegex.Matches(item.file_description))
            {
                var imgUrl = m.Groups[1].Value.Trim();
                if (imgUrl.StartsWith("https://", StringComparison.OrdinalIgnoreCase) && seenPreviewUrls.Add(imgUrl))
                {
                    previews.Add(new JsonObject
                    {
                        ["type"] = "image",
                        ["url"] = imgUrl,
                        ["filename"] = "",
                    });
                    if (previews.Count >= 12) break;
                }
            }
        }

        var dependencyIds = new JsonArray();
        if (appId == 1281930)
            foreach (var id in item.children.Select(child => child.publishedfileid)
                .Where(id => id != 0 && id != item.publishedfileid).Distinct().Take(100))
                dependencyIds.Add(id.ToString());
        var bannerUrl = previews
            .OfType<JsonObject>()
            .FirstOrDefault(p => p["type"]?.GetValue<string>() == "image" &&
                !string.Equals(p["url"]?.GetValue<string>(), item.preview_url, StringComparison.OrdinalIgnoreCase))
            ?["url"]?.GetValue<string>() ?? item.preview_url ?? "";
        var author = kvTags["author"]?.GetValue<string>() ?? "";
        return new JsonObject
        {
            ["appId"] = appId,
            ["id"] = item.publishedfileid.ToString(),
            ["title"] = item.title ?? "",
            ["author"] = author,
            ["description"] = string.IsNullOrWhiteSpace(item.short_description) ? item.file_description ?? "" : item.short_description,
            ["fullDescription"] = item.file_description ?? "",
            ["hasFullDescription"] = !string.IsNullOrWhiteSpace(item.file_description),
            ["creator"] = item.creator.ToString(),
            ["previewUrl"] = item.preview_url ?? "",
            ["bannerUrl"] = bannerUrl,
            ["previewCount"] = previews.Count,
            ["previews"] = previews,
            ["fileName"] = item.filename ?? "",
            ["fileSize"] = item.file_size,
            ["contentHandle"] = item.hcontent_file.ToString(),
            ["subscriptions"] = item.subscriptions,
            ["favorited"] = item.favorited,
            ["views"] = item.views,
            ["commentCount"] = item.num_comments_public,
            ["votesUp"] = item.vote_data?.votes_up ?? 0,
            ["votesDown"] = item.vote_data?.votes_down ?? 0,
            ["timeCreated"] = item.time_created,
            ["timeUpdated"] = item.time_updated,
            ["modSide"] = modSide,
            ["tmlVersions"] = tmlVersions,
            ["languages"] = languages,
            ["features"] = features,
            ["tags"] = tags,
            ["keyValues"] = kvTags,
            ["dependencyIds"] = dependencyIds
        };
    }
}
