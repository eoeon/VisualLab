package com.example.visuallab

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.visuallab.ui.VisualLabApp
import com.example.visuallab.ui.WorkViewModel
import com.example.visuallab.ui.source.SnapshotImportViewModel
import com.example.visuallab.ui.common.LabTheme
import com.example.visuallab.ui.select.PhotoSelectionViewModel
import com.example.visuallab.ui.library.LibraryViewModel
import com.example.visuallab.data.PhotoRepository
import com.example.visuallab.ui.discover.DiscoverViewModel

class MainActivity : ComponentActivity() {
    private val work by viewModels<WorkViewModel> {
        WorkViewModel.factory((application as VisualLabApplication).drafts)
    }

    private val snapshotImport by viewModels<SnapshotImportViewModel> {
        SnapshotImportViewModel.factory((application as VisualLabApplication).insights)
    }
    private val photoSelection by viewModels<PhotoSelectionViewModel> {
        PhotoSelectionViewModel.factory((application as VisualLabApplication).photos)
    }

    private val library by viewModels<LibraryViewModel> {
        val app = application as VisualLabApplication
        LibraryViewModel.factory(app.drafts, app.photos)
    }
    private val discover by viewModels<DiscoverViewModel> {
        val app = application as VisualLabApplication
        DiscoverViewModel.factory(app.insights) { PhotoRepository(app.contentResolver) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        acceptReturn(intent)
        setContent { LabTheme { VisualLabApp(work, snapshotImport, photoSelection, library, discover) } }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        acceptReturn(intent)
    }

    private fun acceptReturn(request: android.content.Intent) {
        if (request.action != android.content.Intent.ACTION_VIEW) return
        val uri = request.data ?: return
        request.data = null
        snapshotImport.link.complete(uri)
    }
}
