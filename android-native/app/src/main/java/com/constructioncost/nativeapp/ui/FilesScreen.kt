package com.constructioncost.nativeapp.ui

import android.text.format.Formatter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.R
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import com.constructioncost.nativeapp.platform.files.AttachmentThumbnail
import com.constructioncost.nativeapp.platform.files.DocumentPolicy
import kotlinx.coroutines.flow.flowOf
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// Files: a grid of everything that is not a drawing, drawings as a list, and one file's page (FileDetail).
// Same saved documents, links and actions as before; only how they are shown changed.

private val tileCorner = 18.dp
private val longDate = DateTimeFormatter.ofPattern("d MMMM yyyy")

@Composable
internal fun DocumentsScreen(vm: LedgerViewModel, actions: UiActions, detail: (String, String) -> Unit, backup: (() -> Unit)? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val documents = remember(project) { vm.repository.attachments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    var filter by rememberSaveable(project) { mutableStateOf(FILES_ALL) }
    var query by rememberSaveable(project) { mutableStateOf("") }
    var searching by rememberSaveable(project) { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val store = remember(context, vm.repository) { AttachmentStore(context, vm.repository) }
    val categories = remember(documents) { (DocumentPolicy.categories + documents.map { it.category }).distinct().sorted() }
    val categoryMenu = remember(categories) { listOf(FILES_ALL to "All categories") + categories.map { FILES_CATEGORY + it to it.ifBlank { "Unclassified" } } }
    val matching = remember(documents, filter, query) { documents.filter { fileMatches(it, filter, query) } }
    val drawings = remember(matching) { matching.filter { it.isDrawing() } }
    val others = remember(matching) { matching.filterNot { it.isDrawing() } }
    val revisions = remember(documents) { revisionCounts(documents) }
    val unlinked = remember(documents) { documents.count { it.referenceCount == 0 } }
    val large = largeText()
    val columns = if (large) 2 else 3
    val tileSize = if (large) 120.dp else 100.dp
    val grid = remember(others, columns) { others.chunked(columns) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item(key = "heading") {
            Box(Modifier.padding(start = 24.dp, end = 12.dp).testTag("files")) {
                PageHeading("Files", "") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        actions.capturePhoto?.let { take -> RoundAction("Take a photo", R.drawable.ic_file_camera, WebColors.blue, Color.White) { take(project) } }
                        RoundAction("Add files", R.drawable.ic_add, WebColors.mint) { adding = true }
                    }
                }
            }
        }
        item(key = "tools") {
            FlowRow(Modifier.padding(horizontal = 12.dp)) {
                // In words, so it is not taken for the top bar's search. Closing also clears, so nothing filters unseen.
                val open = searching || query.isNotBlank()
                TextButton({ searching = !open; query = "" }, Modifier.heightIn(min = 48.dp)) { Text(if (open) "Close file search" else "Search files") }
                actions.manageCapturedPhotos?.let { review -> TextButton({ review(project) }, Modifier.heightIn(min = 48.dp)) { Text("Kept camera photos") } }
            }
        }
        item(key = "chips") {
            ChipStrip {
                PickChip("All", filter == FILES_ALL) { filter = FILES_ALL }
                PickChip("Not linked, $unlinked", filter == FILES_UNLINKED) { filter = FILES_UNLINKED }
                PickChip("Photos", filter == FILES_PHOTOS) { filter = FILES_PHOTOS }
                PickChip("Receipts", filter == FILES_RECEIPTS) { filter = FILES_RECEIPTS }
                PickChip("Drawings", filter == FILES_DRAWINGS) { filter = FILES_DRAWINGS }
                LedgerMenu(categoryMenu, filter, { filter = it }) { open ->
                    PickChip(if (filter.startsWith(FILES_CATEGORY)) filter.removePrefix(FILES_CATEGORY).ifBlank { "Unclassified" } else "Category",
                        filter.startsWith(FILES_CATEGORY), menu = true, onClick = open)
                }
            }
        }
        // Words kept through recreation always bring their box with them.
        if (searching || query.isNotBlank()) item(key = "search") {
            Field("Search file names, categories and notes", query, { query = it }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), showLabel = false)
        }
        if (matching.size != documents.size) item(key = "count") {
            Text("${matching.size} of ${documents.size} files", Modifier.padding(horizontal = 24.dp, vertical = 4.dp), color = WebColors.muted,
                style = MaterialTheme.typography.bodyMedium)
        }
        if (matching.isEmpty()) item(key = "empty") {
            EmptyPanel("No files found", if (documents.isEmpty()) "Add drawings, photos, receipts, CAD files or documents of any format."
                else "Nothing matches. Choose All or change the search.")
        }
        // Record keys carry a prefix: a saved id can be any text, and one equal to a fixed key ("note") crashed the list.
        itemsIndexed(grid, key = { _, row -> "tiles-${row.first().id}" }, contentType = { _, _ -> "tiles" }) { index, row ->
            Row(Modifier.fillMaxWidth().cardRow(index == 0, index == grid.lastIndex).padding(vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { file -> FileTile(file, store, tileSize, large, Modifier.weight(1f)) { detail(file.id, "DOCUMENT") } }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (drawings.isNotEmpty()) {
            item(key = "drawings") { GroupLabel("Drawings") }
            itemsIndexed(drawings, key = { _, file -> "drawing-${file.id}" }, contentType = { _, _ -> "drawing" }) { index, file ->
                DrawingRow(file, drawingSummary(file, revisions), store, Modifier.cardRow(index == 0, index == drawings.lastIndex)) {
                    detail(file.id, "DOCUMENT")
                }
            }
        }
        item(key = "note") {
            Text("Originals stay private on this device, in any format. Export an encrypted backup regularly and keep it somewhere else.",
                Modifier.padding(horizontal = 24.dp, vertical = 16.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (adding) DocumentImportDialog(vm, actions, { adding = false })
}

/** A round 52dp button; its words are for TalkBack. */
@Composable
private fun RoundAction(label: String, icon: Int, container: Color, ink: Color = WebColors.ink, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(52.dp).semantics { contentDescription = label },
        colors = IconButtonDefaults.iconButtonColors(containerColor = container, contentColor = ink)) {
        Icon(painterResource(icon), null, Modifier.size(26.dp))
    }
}

private enum class Glyph { SLIP, PLAN, FILE }

private fun AttachmentInfo.glyph() = when { isDrawing() -> Glyph.PLAN; isReceipt() -> Glyph.SLIP; else -> Glyph.FILE }

private fun DrawScope.drawSvg(data: String, color: Color, style: DrawStyle = Fill) = drawPath(PathParser().parsePathString(data).toPath(), color, style = style)

/** The picture of a file that has no photo to show: a receipt, a plan, or a page with its type written on it. */
@Composable
private fun FileGlyph(file: AttachmentInfo, modifier: Modifier = Modifier) {
    val glyph = file.glyph()
    Box(modifier.background(when (glyph) { Glyph.SLIP -> Color(0xFF8A9A93); Glyph.PLAN -> Color(0xFF23506B); Glyph.FILE -> WebColors.blueSoft }), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val line = Stroke(3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            scale(size.minDimension / 100f, pivot = Offset.Zero) {
                when (glyph) {
                    Glyph.SLIP -> {
                        drawSvg("M26 10h48v80l-8-5-8 5-8-5-8 5-8-5-8 5z", Color.White)
                        drawSvg("M34 24h32M34 36h32M34 48h20M34 66h32", WebColors.muted, line)
                    }
                    Glyph.PLAN -> drawSvg("M18 20h64v60H18zM18 48h34M52 20v60M52 60h30M34 48v32", Color(0xFFCFE6F2), Stroke(2.5f))
                    Glyph.FILE -> {
                        drawSvg("M28 10h30l16 16v64H28z", Color.White)
                        drawSvg("M58 10v16h16", WebColors.muted, Stroke(2.5f, join = StrokeJoin.Round))
                        drawSvg("M36 40h30M36 52h30", WebColors.muted, line)
                    }
                }
            }
        }
        if (glyph == Glyph.FILE) Text(fileTypeLabel(file), Modifier.align(BiasAlignment(0f, .35f)), color = WebColors.ink,
            fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** A photo as a thumbnail (the shared, size-capped cache), anything else as its glyph. */
@Composable
private fun FileImage(file: AttachmentInfo, store: AttachmentStore, size: Dp, modifier: Modifier) {
    if (file.isPhoto()) AttachmentThumbnail(file, store, size, modifier, description = null) { FileGlyph(file, Modifier.fillMaxSize()) }
    else FileGlyph(file, modifier)
}

/** Linked or not, in an icon and a word; the same words are read out by TalkBack. */
@Composable
private fun LinkBadge(referenceCount: Int, modifier: Modifier = Modifier) {
    val linked = referenceCount > 0
    Row(modifier.heightIn(min = 26.dp).clip(CircleShape).background(if (linked) Color.White else WebColors.alert).padding(horizontal = 8.dp)
        .clearAndSetSemantics { contentDescription = linkWords(referenceCount) },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val ink = if (linked) WebColors.ink else WebColors.alertInk
        if (linked) Icon(painterResource(R.drawable.ic_file_clip), null, Modifier.size(14.dp), ink) else WebIcon("close", Modifier.size(14.dp), ink)
        Text(if (linked) "$referenceCount" else "None", color = ink, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun FileTile(file: AttachmentInfo, store: AttachmentStore, size: Dp, large: Boolean, modifier: Modifier, open: () -> Unit) {
    Column(modifier.clickable(role = Role.Button, onClick = open), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box {
            FileImage(file, store, size, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(tileCorner)))
            LinkBadge(file.referenceCount, Modifier.align(Alignment.BottomEnd).padding(7.dp))
        }
        Text(file.name, maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun DrawingRow(file: AttachmentInfo, summary: String, store: AttachmentStore, modifier: Modifier, open: () -> Unit) {
    Row(modifier.clickable(role = Role.Button, onClick = open).heightIn(min = 76.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        FileImage(file, store, 60.dp, Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(file.name, style = MaterialTheme.typography.titleMedium)
            Text(summary, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
        }
        WebIcon("chevron", Modifier.size(20.dp), WebColors.ink)
    }
}

// ---- One file ----

@Composable
internal fun FileDetail(vm: LedgerViewModel, id: String, actions: UiActions, detail: (String, String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val files = remember(project) { vm.repository.attachments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val classifications = remember(project) { vm.repository.classifications(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val audits = remember(id, project) { vm.repository.audits(id, "attachments", project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val file = files.firstOrNull { it.id == id && it.projectId == project }
    if (file == null) {
        Text("This file is not in the selected project.", Modifier.padding(16.dp))
        return
    }
    FileDetailBody(vm, file, files, classifications, audits, actions, detail)
}

@Composable
private fun FileDetailBody(vm: LedgerViewModel, row: AttachmentInfo, files: List<AttachmentInfo>, classifications: List<ClassificationInfo>,
    audits: List<AuditInfo>, actions: UiActions, detail: (String, String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = row.projectId
    val context = LocalContext.current
    val store = remember(context, vm.repository) { AttachmentStore(context, vm.repository) }
    // Drafts survive opening the viewer, which replaces this whole screen, and recreation.
    var documentCategory by rememberSaveable(row.id, row.revision) { mutableStateOf(row.category) }
    var documentStatus by rememberSaveable(row.id, row.revision) { mutableStateOf(row.status) }
    var documentRevisionLabel by rememberSaveable(row.id, row.revision) { mutableStateOf(row.revisionLabel) }
    var documentWork by rememberSaveable(row.id, row.revision) { mutableStateOf(row.work) }
    var documentPlace by rememberSaveable(row.id, row.revision) { mutableStateOf(row.place) }
    var documentNotes by rememberSaveable(row.id, row.revision) { mutableStateOf(row.notes) }
    var name by rememberSaveable(row.id, row.revision) { mutableStateOf(row.name) }
    var renaming by rememberSaveable(row.id, row.revision) { mutableStateOf(false) }
    var linkOpen by rememberSaveable(row.id) { mutableStateOf(false) }
    var linkType by rememberSaveable(row.id) { mutableStateOf("EXPENSE") }
    var linkQuery by rememberSaveable(row.id) { mutableStateOf("") }
    var linkPage by rememberSaveable(row.id) { mutableIntStateOf(0) }
    var linkTarget by rememberSaveable(row.id) { mutableStateOf("") }
    var linkTargetLabel by rememberSaveable(row.id) { mutableStateOf("") }
    var unlinkTarget by remember(row.id) { mutableStateOf<Pair<String, String>?>(null) }

    // What this file is proof for. The links come in one read; each is then shown from its own record.
    val linkSnapshot = ledgerLookup(vm, row.id, project, row.referenceCount, audits) { vm.repository.attachmentLinks(row.id) }
    val heldLinks = remember(row.id) { arrayOfNulls<List<Pair<String, String>>>(1) }
    linkSnapshot?.let { heldLinks[0] = it.value }
    val links = heldLinks[0] ?: return StartupScreen("Loading saved entry")
    val payments = remember(project, links.any { it.first == "PAYMENT" }) {
        if (links.any { it.first == "PAYMENT" }) vm.repository.payments(project) else flowOf(emptyList())
    }.readLedger(vm)
    val notes = remember(project, links.any { it.first == "NOTE" }) {
        if (links.any { it.first == "NOTE" }) vm.repository.notes(project) else flowOf(emptyList())
    }.readLedger(vm)
    val bills = ledgerLookup(vm, links, project, audits) {
        links.filter { it.first == "EXPENSE" }.associate { it.second to vm.repository.expenseRow(it.second) }
    }
    val heldLines = remember(row.id) { arrayOfNulls<List<ProofLine>>(1) }
    if (payments != null && notes != null && bills != null) heldLines[0] = proofLines(links, bills.value, payments, notes)
    val lines = heldLines[0]

    val loadedLinkCandidates = remember(project, linkOpen, linkType, linkQuery, linkPage) {
        if (linkOpen && linkQuery.length <= 200) vm.repository.activity(project, 76, linkPage * 75, includeExpenses = true, query = linkQuery, recordType = linkType)
        else flowOf(emptyList())
    }.readLedger(vm)
    val linkCandidates = loadedLinkCandidates.orEmpty()
    val large = largeText()

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "heading") {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(row.name, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    LedgerMenu(listOf("rename" to "Rename", "revision" to "Import new revision", "delete" to "Delete original"), "", { choice ->
                        when (choice) {
                            "rename" -> renaming = true
                            "revision" -> actions.newRevision(row)
                            "delete" -> actions.deleteDocument(row) // MainActivity asks for confirmation
                        }
                    }) { open ->
                        IconButton(open, Modifier.size(48.dp).semantics { contentDescription = "More actions" }) { Icon(painterResource(R.drawable.ic_file_more), null) }
                    }
                }
            }
            item(key = "hero") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    // Decoded at 180dp whatever it is drawn at: the thumbnail cache is shared with the grid.
                    FileImage(row, store, 180.dp, Modifier.widthIn(max = 270.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(28.dp)))
                }
            }
            item(key = "proof") {
                WhiteCard {
                    CardHeading("Proof for")
                    when {
                        lines == null -> Text("Loading linked entries", color = WebColors.muted)
                        lines.isEmpty() -> Text("Not linked to any entry yet. Link it to a bill, a payment or a work log so the proof stays with the record.", color = WebColors.muted)
                        else -> lines.forEachIndexed { index, line ->
                            LedgerLine(line.title, line.subtitle, line.paise, { RecordMark(line.kind, size = 40.dp) }, status = line.status, warn = line.status.isNotBlank(),
                                style = if (line.kind == RecordKind.CASH) AmountStyle.CASH_OUT else AmountStyle.PLAIN, divider = index > 0) { detail(line.id, line.type) }
                            TextButton({ unlinkTarget = line.type to line.id }, Modifier.align(Alignment.End).heightIn(min = 48.dp).semantics {
                                contentDescription = "Unlink from ${eventLabel(line.type)} ${line.title}"
                            }, enabled = !state.saving) { Text("Unlink") }
                        }
                    }
                    FilledTonalButton({ linkOpen = !linkOpen }, Modifier.heightIn(min = 48.dp)) {
                        Text(if (linkOpen) "Close the link form" else "Link to another entry")
                    }
                    if (linkOpen) {
                        Choice("Record type", linkType, listOf("EXPENSE" to "Bill", "PAYMENT" to "Payment", "NOTE" to "Work log"), {
                            linkType = it; linkTarget = ""; linkTargetLabel = ""; linkPage = 0
                        }, allowNone = false)
                        Field("Search records", linkQuery, { linkQuery = it; linkPage = 0 })
                        if (loadedLinkCandidates == null) Text("Loading records")
                        if (linkQuery.length > 200) Text("Search must be 200 characters or less.", color = MaterialTheme.colorScheme.error)
                        val options = linkCandidates.take(75)
                            .filter { candidate -> links.none { it.first == linkType && it.second == candidate.id } }
                            .map { candidate -> candidate.id to
                                "${candidate.title} · ${candidate.date}${candidate.amountPaise?.let { " · ${Money.format(it)}" }.orEmpty()}" }
                        val retained = linkTarget.takeIf { it.isNotBlank() && options.none { option -> option.first == it } }
                            ?.let { it to linkTargetLabel }
                        val choices = listOfNotNull(retained) + options
                        if (loadedLinkCandidates != null && choices.isEmpty() && linkQuery.length <= 200) Text("No unlinked records on this page.")
                        Choice("Ledger entry", linkTarget, choices, { selected ->
                            linkTarget = selected
                            linkTargetLabel = choices.firstOrNull { it.first == selected }?.second.orEmpty()
                        }, allowNone = false)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton({ linkPage-- }, Modifier.weight(1f), enabled = linkPage > 0) { Text("Previous records") }
                            OutlinedButton({ linkPage++ }, Modifier.weight(1f), enabled = linkCandidates.size > 75) { Text("Next records") }
                        }
                        FilledTonalButton({
                            val selectedType = linkType
                            val selectedId = linkTarget
                            vm.command("Document linked") {
                                when (selectedType) {
                                    "EXPENSE" -> vm.repository.linkAttachment(row.id, expenseId = selectedId)
                                    "PAYMENT" -> vm.repository.linkAttachment(row.id, paymentId = selectedId)
                                    "NOTE" -> vm.repository.linkAttachment(row.id, noteId = selectedId)
                                    else -> error("Choose a record type")
                                }
                                linkTarget = ""; linkTargetLabel = ""
                            }
                        }, enabled = !state.saving && loadedLinkCandidates != null && linkTarget.isNotBlank() && linkQuery.length <= 200) { Text("Link document") }
                    }
                }
            }
            item(key = "facts") {
                WhiteCard {
                    val added = Instant.ofEpochMilli(row.createdAt).atZone(ZoneId.systemDefault()).toLocalDate().format(longDate)
                    listOfNotNull("Category" to row.category.ifBlank { "Unclassified" },
                        ("Stage" to row.work).takeIf { row.work.isNotBlank() }, ("Place" to row.place).takeIf { row.place.isNotBlank() },
                        ("Status" to row.status).takeIf { row.status.isNotBlank() }, ("Revision" to row.revisionLabel).takeIf { row.revisionLabel.isNotBlank() },
                        "Added" to added, "Size" to Formatter.formatShortFileSize(context, row.size), "Type" to row.mimeType,
                        ("Notes" to row.notes).takeIf { row.notes.isNotBlank() }
                    ).forEach { (label, value) -> Fact(label, value, large) }
                    HorizontalDivider(color = WebColors.line)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(painterResource(R.drawable.ic_file_shield), null, Modifier.size(26.dp), WebColors.settled)
                        Text("Original kept exactly as added", style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
            item(key = "share") {
                // Two across, one under the other at large text.
                val share: @Composable (Modifier) -> Unit = { FilledTonalButton({ actions.shareDocument(row.id) }, it.heightIn(min = 52.dp)) { Text("Share") } }
                val copy: @Composable (Modifier) -> Unit = { FilledTonalButton({ actions.exportDocument(row) }, it.heightIn(min = 52.dp)) { Text("Save a copy") } }
                if (large) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { share(Modifier.fillMaxWidth()); copy(Modifier.fillMaxWidth()) }
                else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) { share(Modifier.weight(1f)); copy(Modifier.weight(1f)) }
            }
            item(key = "document-details-${row.id}") {
                WhiteCard {
                    Section("Edit details") {
                        Text("SHA-256 ${row.sha256}")
                        Choice("Suggested category", documentCategory, DocumentPolicy.categories.map { it to it }, { documentCategory = it })
                        Field("Category", documentCategory, { documentCategory = it })
                        Field("Status", documentStatus, { documentStatus = it })
                        Field("Revision label", documentRevisionLabel, { documentRevisionLabel = it })
                        Field("Work", documentWork, { documentWork = it })
                        val stages = classifications.filter { it.kind == "STAGE" && it.parentId == null && !it.archived }
                            .sortedWith(compareBy<ClassificationInfo> { it.sortOrder }.thenBy { it.name })
                            .distinctBy { it.name }
                        ClassificationChoice(vm, project, "Suggested work stage", stages.firstOrNull { it.name == documentWork }?.id ?: documentWork,
                            stages.map { it.id to it.name }, classifications, "STAGE", nested = false,
                            choose = { id -> documentWork = stages.firstOrNull { it.id == id }?.name.orEmpty() }, onCreated = { documentWork = it.name })
                        Text("Choose a stage or keep your custom Work text.", style = MaterialTheme.typography.bodySmall)
                        Field("Place", documentPlace, { documentPlace = it })
                        Field("Notes", documentNotes, { documentNotes = it }, multiline = true)
                        FilledTonalButton({ vm.command("Document details saved") {
                            vm.repository.saveAttachmentDetails(row.id, row.revision, documentCategory, documentStatus,
                                documentRevisionLabel, documentWork, documentPlace, documentNotes)
                        } }, enabled = !state.saving) { Text("Save document details") }
                    }
                }
            }
            val rootId = row.parentId ?: row.id
            val others = files.filter { (it.id == rootId || it.parentId == rootId) && it.id != row.id }
            if (others.isNotEmpty()) {
                item(key = "family") { GroupLabel("Revision family") }
                items(others, key = { "family-${it.id}" }) { related ->
                    RecordCard(related.name, "Original preserved · ${Formatter.formatShortFileSize(context, related.size)}") { detail(related.id, "DOCUMENT") }
                }
            }
            state.actionError?.let { message -> item(key = "error") { Text(message, color = MaterialTheme.colorScheme.error) } }
            item(key = "history") { GroupLabel("Change history") }
            items(audits, key = { "audit-${it.id}" }) { audit ->
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = Color.White) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) {
                        Section("${changeTitle(audit.action, audit.recordType)} · ${Instant.ofEpochMilli(audit.createdAt).atZone(ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm"))}") { AuditChanges(audit) }
                    }
                }
            }
        }
        SaveBar { Button({ actions.viewDocument(row) }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Open") } }
    }
    if (renaming) AlertDialog(onDismissRequest = { renaming = false }, title = { Text("Rename file") },
        text = { Field("Document name", name, { name = it }) },
        confirmButton = { TextButton({ renaming = false; actions.renameDocument(row, name.trim()) }, enabled = name.isNotBlank() && name.trim() != row.name) { Text("Rename") } },
        dismissButton = { TextButton({ renaming = false }) { Text("Cancel") } })
    unlinkTarget?.let { selected ->
        Confirm("Unlink document?", "The original document stays in private storage. Only its link to this entry is removed.",
            { vm.command("Document unlinked") { vm.repository.unlinkAttachment(row.id, selected.first, selected.second) } }, { unlinkTarget = null })
    }
}

@Composable
private fun WhiteCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(30.dp), color = Color.White) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun CardHeading(text: String) { Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge) }

/** A label and its value; they stack at very large text. */
@Composable
private fun Fact(label: String, value: String, stacked: Boolean) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (stacked) Column {
            Text(label, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.titleMedium)
        } else {
            Text(label, Modifier.width(96.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
            Text(value, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        }
    }
}
