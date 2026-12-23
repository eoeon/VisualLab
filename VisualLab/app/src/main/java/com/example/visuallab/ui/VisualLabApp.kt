package com.example.visuallab.ui

import androidx.compose.runtime.*
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.*
import com.example.visuallab.ui.common.*
import com.example.visuallab.ui.compose.ComposeScreen
import com.example.visuallab.ui.compose.ComposeWorkbench
import com.example.visuallab.ui.discover.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.util.UUID
import com.example.visuallab.ui.select.SelectScreen
import com.example.visuallab.ui.select.ImportedReference
import com.example.visuallab.domain.*
import com.example.visuallab.ui.select.PhotoSelectionViewModel
import com.example.visuallab.ui.select.PhotoState
import com.example.visuallab.ui.select.ThumbnailLab
import com.example.visuallab.ui.library.*
import com.example.visuallab.ui.source.SnapshotImport
import com.example.visuallab.ui.source.InstagramPagination
import com.example.visuallab.ui.source.SnapshotImportViewModel

@Composable
fun VisualLabApp(work: WorkViewModel, snapshotImport: SnapshotImportViewModel, photoSelection: PhotoSelectionViewModel,
                 library: LibraryViewModel, discover: DiscoverViewModel) {
    val state by work.state.collectAsStateWithLifecycle()
    val imported by snapshotImport.session.collectAsStateWithLifecycle()
    val discovery by discover.state.collectAsStateWithLifecycle()
    val goal = Goal.entries[state.goal]
    val filter = discovery.filter
    val unit = if (goal == Goal.REACH) DisplayUnit.COUNT else discovery.unit
    val instagram by snapshotImport.link.state.collectAsStateWithLifecycle()
    val allowExamples = !instagram.active && imported == null && !discovery.expired && !discovery.cleared
    LifecycleResumeEffect(discover) {
        snapshotImport.link.foreground(true)
        discover.expireIfNeeded()
        onPauseOrDispose { snapshotImport.link.foreground(false) }
    }
    val photos by photoSelection.state.collectAsStateWithLifecycle()
    val editing by library.editor.collectAsStateWithLifecycle()
    var pendingOpen by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun openOther(action: () -> Unit) {
        if (editing?.dirty == true) pendingOpen = action else action()
    }
    LaunchedEffect(editing?.draft?.slots) {
        editing?.takeIf { it.fromSelect }?.let { current ->
            photoSelection.syncEditedOrder(current.draft.slots.map { it.uri })
        }
    }
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val current = if (entry?.destination?.route == "thumbnail") Tab.Select
        else Tab.entries.find { it.name == entry?.destination?.route } ?: Tab.Discover

    val route = entry?.destination?.route
    val realRoute = route == "library" || route == "post/{bundle}/{parent}" || route == "thumbnail"
    val showExamples = !realRoute && when (current) {
        Tab.Discover -> allowExamples
        Tab.Select -> photos.photos.isEmpty() && allowExamples
        Tab.Compose -> allowExamples && photos.photos.isEmpty() && editing == null
    }
    val keep = photos.photos.map { it.uri }.toSet()
    val demoSession = (route == Tab.Discover.name || route == "post/{bundle}/{parent}" ||
        route == Tab.Select.name && discovery.references.isNotEmpty()) &&
        discovery.snapshot?.source == com.example.visuallab.data.source.Source.DEMO
    fun openTab(target: Tab) {
        while (nav.currentDestination?.route in setOf("library", "post/{bundle}/{parent}", "thumbnail")) {
            if (!nav.popBackStack()) break
        }
        nav.navigate(target.name) {
            popUpTo(Tab.Discover.name) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    LabScaffold(current, showExamples = showExamples, demoSession = demoSession, onLibrary = {
        nav.navigate("library") { launchSingleTop = true }
    }, secondary = route.takeIf { realRoute }, back = { nav.popBackStack() }, navigate = { target ->
        if (target != current || realRoute) openTab(target)
    }) {
        NavHost(nav, startDestination = Tab.Discover.name) {
            composable(Tab.Discover.name) {
                DiscoverScreen(state.goal, work::goal, !allowExamples,
                    importer = { SnapshotImport(snapshotImport) },
                    importedContent = {
                        if (discovery.expired && !instagram.active) Caption("세션이 만료되었습니다. 다시 연결하거나 스냅샷을 가져오세요.")
                        if (discovery.cleared && !instagram.active) Caption("세션을 지웠습니다. 다시 연결하거나 기기 사진으로 시작하세요.")
                        InstagramPagination(snapshotImport.link, discovery.snapshot?.parents?.size ?: 0)
                        ImportedPosts(discovery, discover, goal, work::goal, unit, discover::unit,
                            filter, discover::filter, onOpen = { id ->
                                discovery.snapshot?.let { nav.navigate("post/${it.bundleKey}/$id") }
                            }, onSelect = { openTab(Tab.Select) })
                    })
            }
            composable("post/{bundle}/{parent}") { post ->
                val sameSession = discovery.snapshot?.bundleKey?.toString() == post.arguments?.getString("bundle")
                val parent = if (sameSession) post.arguments?.getString("parent")?.let(UUID::fromString) else null
                PostScreen(discovery, parent, discover, { openTab(Tab.Select) }) { nav.popBackStack() }
            }
            composable(Tab.Select.name) {
                val evidence = remember(discovery, goal, unit, filter) {
                    discovery.snapshot?.let { snapshot ->
                        val bundle = discovery.withPostContexts(snapshot)
                        val selected = discovery.selectedReference ?: return@let null
                        val posts = if (discovery.mode == DiscoverMode.STRICT) {
                            CohortRules.evaluate(bundle, goal, unit, CohortFilter(targetHours = 168, toleranceHours = 6),
                                discovery.photos.filterValues { it.confirmed }.keys).posts
                        } else CohortRules.latest(bundle, goal, unit, CohortFilter())
                        posts.firstOrNull { it.parent.parentKey == selected }
                    }
                }
                SelectScreen(state, work::candidate, photoSelection,
                    exampleAllowed = allowExamples,
                    hasImportedReferences = discovery.references.isNotEmpty(),
                    referencePosition = discovery.referenceSlides[discovery.selectedReference] ?: 0,
                    onThumbnailLab = { nav.navigate("thumbnail") { launchSingleTop = true } },
                    onCompose = {
                        val selection = photoSelection.state.value
                        selection.ordered()?.let { order ->
                            if (editing?.fromSelect == true && editing?.draft?.slots?.map { it.uri } == order) {
                                if (photoSelection.confirm(goal.label)) {
                                    library.goal(goal.label)
                                    openTab(Tab.Compose)
                                }
                            } else openOther {
                                if (photoSelection.state.value.ordered() == order && photoSelection.confirm(goal.label)) {
                                    val seed = photoSelection.state.value.photos.filter { it.uri in order }.associate {
                                        it.uri to (it.state as PhotoState.Ready).result
                                    }
                                    library.start(order, goal.label, { openTab(Tab.Compose) }, seed)
                                }
                            }
                        }
                    }) { useImported, content ->
                    ImportedReference(discovery, discover, goal, evidence, unit, useImported, content)
                }
            }
            composable("thumbnail") {
                ThumbnailLab(photoSelection) { nav.popBackStack() }
            }
            composable(Tab.Compose.name) {
                when {
                    editing != null -> ComposeWorkbench(library, keep) {
                        val parent = discovery.selectedReference
                        val position = discovery.referenceSlides[parent]
                        val bundle = discovery.snapshot
                        val photo = position?.let { discovery.photos[parent]?.takeIf { it.confirmed }?.slots?.get(it) }
                        if (bundle != null && photo != null) {
                            var show by remember { mutableStateOf(false) }
                            TextButton(onClick = { show = !show }) {
                                Text(if (show) "참고 사진 접기" else "Discover 참고 사진 ${position + 1} 보기")
                            }
                            if (show) ReferencePreview(bundle.bundleKey, photo, discover, "참고 사진", height = 145)
                        }
                    }
                    keep.isEmpty() && allowExamples -> ComposeScreen(state, work::frame)
                    else -> Page("Compose") {
                        Caption("Select에서 사진과 표지를 확정하세요.")
                        OutlinedButton(onClick = { openTab(Tab.Select) }) { Text("Select로 돌아가기") }
                    }
                }
            }
            composable("library") {
                LibraryScreen(library, keep, requestOpen = { id, action ->
                    if (editing?.draft?.id == id) action() else openOther(action)
                }) { openTab(Tab.Compose) }
            }
        }
    }
    pendingOpen?.let { action ->
        AlertDialog(onDismissRequest = { pendingOpen = null },
            title = { Text("다른 작업을 열까요?") },
            text = { Text("다른 작업을 열면 저장하지 않은 수정이 사라집니다.") },
            confirmButton = { TextButton(onClick = { pendingOpen = null; action() }) { Text("버리고 열기") } },
            dismissButton = { TextButton(onClick = { pendingOpen = null }) { Text("편집 유지") } })
    }
}
