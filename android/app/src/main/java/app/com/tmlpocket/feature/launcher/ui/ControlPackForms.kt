package app.com.tmlpocket.feature.launcher.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.com.tmlpocket.R
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

@Composable
internal fun PackHeading(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier, fontSize = (LocalConfiguration.current.screenWidthDp * .02f).coerceIn(14f,19f).sp,
        fontWeight = FontWeight.Bold)
}

@Composable
internal fun PackButton(label: String, icon: Int? = null, enabled: Boolean = true, primary: Boolean = false,
    accessibility: String = label, modifier: Modifier = Modifier, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val face = if (primary) Modifier.tmlRim(shape).background(colors.primaryContainer,shape).border(1.dp,colors.onSurface,shape) else Modifier
    Row(modifier.heightIn(min=36.dp).then(face).clickable(enabled=enabled,onClick=click)
        .then(if(accessibility != label) Modifier.semantics { contentDescription = accessibility } else Modifier)
        .padding(horizontal=if(primary) 8.dp else 5.dp), verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
        val color = colors.onSurfaceVariant.copy(alpha=if(enabled) 1f else .45f)
        if (icon != null) Icon(painterResource(icon),null,Modifier.size(16.dp),tint=color)
        Text(label, color=color,fontSize=13.sp)
    }
}

@Composable
internal fun PackSelect(label: String, value: String, enabled: Boolean, modifier: Modifier, entries: @Composable (() -> Unit) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    Box(modifier) {
        Row(Modifier.fillMaxWidth().height(43.dp).background(colors.surfaceVariant.copy(alpha=.45f),shape)
            .border(1.dp,colors.outline,shape).clickable(enabled=enabled) { expanded=true }.semantics { contentDescription=label }
            .padding(start=15.dp,end=5.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(value,Modifier.weight(1f),fontSize=14.sp,maxLines=1)
            Text("⌄", fontSize=15.sp)
        }
        LauncherSelectMenu(expanded,{ expanded=false }) { entries { expanded=false } }
    }
}

@Composable
private fun PackTextField(label: String, value: String, enabled: Boolean, modifier: Modifier = Modifier,
    multiline: Boolean = false, change: (String)->Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    Column(modifier) {
        Text(label,color=colors.onSurfaceVariant,fontSize=12.sp)
        BasicTextField(value,change,Modifier.fillMaxWidth().heightIn(min=if(multiline) 48.dp else 30.dp)
            .background(colors.surfaceVariant.copy(alpha=.45f),shape).border(1.dp,colors.outline,shape)
            .semantics { contentDescription=label }.padding(horizontal=7.dp,vertical=4.dp),enabled=enabled,singleLine=!multiline,
            textStyle=TextStyle(color=colors.onSurface,fontSize=13.sp))
    }
}

@Composable
internal fun NewControlPack(ui: LauncherUi, enabled: Boolean, close: () -> Unit, save: (JSONObject) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var author by rememberSaveable { mutableStateOf("") }
    var version by rememberSaveable { mutableStateOf("1.0") }
    var description by rememberSaveable { mutableStateOf("") }
    val wide = LocalConfiguration.current.screenWidthDp > 820
    Column(if(wide) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        PackHeading(ui.t("保存当前布局为包"))
        Column(if(wide) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            PackTextField(ui.t("布局包名称"), name, enabled) { name=it.take(80) }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                PackTextField(ui.t("作者"),author,enabled,Modifier.weight(1f)) { author=it.take(128) }
                PackTextField(ui.t("版本"),version,enabled,Modifier.weight(1f)) { version=it.take(64) }
            }
            PackTextField(ui.t("布局说明"),description,enabled,multiline=true) { description=it.take(4096) }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            PackButton(ui.t("保存"),enabled=enabled && name.isNotBlank(),primary=true,modifier=Modifier.weight(1f)) {
                save(params("name" to name.trim(),"author" to author.trim(),"layoutVersion" to version.trim(),"description" to description.trim()))
            }
            PackButton(ui.t("取消"),enabled=enabled,primary=true,modifier=Modifier.weight(1f), click=close)
        }
    }
}

@Composable
internal fun PackFilePane(ui: LauncherUi, exporting: Boolean, packName: String, busy: Boolean, close: () -> Unit, choose: (JSONObject) -> Unit) {
    var root by rememberSaveable { mutableStateOf("") }
    var path by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var filename by rememberSaveable(packName) { mutableStateOf(packName) }
    var retry by remember { mutableIntStateOf(0) }
    var listing by remember(root,path,page,retry) { mutableStateOf<JSONObject?>(null) }
    var error by remember(root,path,page,retry) { mutableStateOf("") }
    LaunchedEffect(root,path,page,retry) {
        try {
            listing = if(root.isEmpty()) ui.request("files.roots") as JSONObject else ui.request("files.list",
                params("root" to root,"path" to path,"offset" to page*100,"kind" to if(exporting) "control-layout-folder" else "control-layout")) as JSONObject
            if(page>0 && page*100 >= (listing?.optInt("total") ?: 0)) page=0
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { error=e.localizedMessage.orEmpty() }
    }
    val bounded = !exporting || LocalConfiguration.current.screenWidthDp > 820
    Column(if(bounded) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            PackHeading(ui.t(if(exporting) "导出布局包" else "导入布局包"),Modifier.weight(1f))
            PackButton(ui.t("取消"),enabled=!busy,primary=true,click=close)
        }
        if(root.isNotEmpty()) PackButton("‹　" + path.ifEmpty { ui.t("存储位置") },enabled=!busy) {
            if(path.isEmpty()) root="" else path=path.substringBeforeLast('/', "")
            page=0
        }
        if(exporting) PackTextField(ui.t("文件名"),filename,!busy) { filename=it.take(80) }
        Column(if(bounded) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth()) {
            if(error.isNotEmpty()) PackButton(ui.t(error) + " · " + ui.t("刷新")) { retry++ }
            val items = listing?.optJSONArray(if(root.isEmpty()) "roots" else "entries").objects()
            if(listing!=null && items.isEmpty()) Text(ui.t("当前目录中没有匹配项"),fontSize=12.sp)
            items.forEach { item ->
                val folder=root.isEmpty() || item.optBoolean("directory")
                val label=if(root.isEmpty()) ui.t(item.optString("label")) else item.optString("name")
                Row(Modifier.fillMaxWidth().height(38.dp).clickable(enabled=!busy) {
                    if(root.isEmpty()) { root=item.getString("id"); path=""; page=0 }
                    else if(folder) { path=item.getString("path"); page=0 }
                    else choose(params("root" to root,"path" to item.getString("path")))
                }.padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    Icon(painterResource(if(folder) R.drawable.launcher_folder else R.drawable.launcher_file),null,Modifier.size(16.dp))
                    Text(label,fontSize=13.sp)
                }
            }
        }
        val total=listing?.optInt("total") ?: 0
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            if(total>100) {
                PackButton("‹",enabled=page>0 && !busy) { page-- }
                Text("${page+1}/${(total+99)/100}")
                PackButton("›",enabled=(page+1)*100<total && !busy) { page++ }
            }
            if(exporting) PackButton(ui.t("导出"),enabled=root.isNotEmpty() && filename.isNotBlank() && listing!=null && !busy,primary=true) {
                choose(params("root" to root,"path" to path,"name" to filename.trim()))
            }
        }
    }
}
