package com.drivepool.app.ui.screens.preview

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.drivepool.app.data.repository.StoragePoolRepository
import com.drivepool.app.domain.model.formatBytes
import com.drivepool.app.ui.components.ErrorBanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilePreviewScreen(
    fileId: String,
    fileName: String,
    mimeType: String,
    fileSize: Long,
    poolRepository: StoragePoolRepository,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var downloadedFile by remember { mutableStateOf<File?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(fileId) {
        isLoading = true
        errorMessage = null
        try {
            downloadedFile = poolRepository.downloadToCache(fileId) { p -> progress = p }
        } catch (err: Exception) {
            errorMessage = err.message ?: "Unable to download file."
        } finally {
            isLoading = false
        }
    }

    val saveAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(mimeType.ifBlank { "*/*" })
    ) { uri ->
        val local = downloadedFile
        if (uri != null && local != null) {
            scope.launch(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    local.inputStream().use { input -> input.copyTo(out) }
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(fileName, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    val fileReady = downloadedFile != null
                    IconButton(
                        onClick = {
                            downloadedFile?.let { file ->
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = mimeType
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Share $fileName"))
                            }
                        },
                        enabled = fileReady
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "Share file")
                    }
                    IconButton(
                        onClick = { saveAsLauncher.launch(fileName) },
                        enabled = fileReady
                    ) {
                        Icon(Icons.Default.Download, contentDescription = "Save to phone")
                    }
                    IconButton(
                        onClick = {
                            downloadedFile?.let { file ->
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uri, mimeType)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching { context.startActivity(intent) }
                                    .onFailure {
                                        errorMessage = "No app found on this phone to open $mimeType."
                                    }
                            }
                        },
                        enabled = fileReady
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open externally")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            errorMessage?.let { msg ->
                ErrorBanner(
                    message = msg,
                    onDismiss = { errorMessage = null }
                )
                Spacer(Modifier.height(12.dp))
            }

            if (isLoading) {
                Text("Downloading from Drive (${formatBytes(fileSize)})...")
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                val file = downloadedFile
                if (file == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("File could not be loaded.")
                    }
                } else {
                    PreviewBody(
                        file = file,
                        mimeType = mimeType,
                        onSaveToPhone = { saveAsLauncher.launch(fileName) },
                        onOpenExternal = {
                            val uri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file
                            )
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, mimeType)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            runCatching { context.startActivity(intent) }
                                .onFailure {
                                    errorMessage = "No app found on this phone to open $mimeType."
                                }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewBody(
    file: File,
    mimeType: String,
    onSaveToPhone: () -> Unit,
    onOpenExternal: () -> Unit
) {
    when {
        mimeType.startsWith("image/") -> {
            AsyncImage(
                model = file,
                contentDescription = file.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }

        mimeType == "application/pdf" -> {
            PdfPagesPreview(file = file)
        }

        mimeType.startsWith("text/") ||
            mimeType == "application/json" ||
            mimeType == "application/xml" -> {
            var textContent by remember(file) { mutableStateOf("Loading text...") }
            LaunchedEffect(file) {
                textContent = withContext(Dispatchers.IO) {
                    file.inputStream().bufferedReader().use { reader ->
                        val chars = CharArray(64 * 1024)
                        val count = reader.read(chars)
                        if (count <= 0) "(Empty file)" else String(chars, 0, count)
                    }
                }
            }
            Text(
                text = textContent,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
            )
        }

        else -> {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Downloaded ${file.name} (${formatBytes(file.length())})",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Type: $mimeType",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onOpenExternal) {
                        Text("Open with App")
                    }
                    OutlinedButton(onClick = onSaveToPhone) {
                        Text("Save Copy")
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfPagesPreview(file: File) {
    var pages by remember(file) { mutableStateOf<List<Bitmap>>(emptyList()) }
    LaunchedEffect(file) {
        pages = withContext(Dispatchers.IO) {
            val rendered = mutableListOf<Bitmap>()
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val maxPages = renderer.pageCount.coerceAtMost(20)
                    for (i in 0 until maxPages) {
                        renderer.openPage(i).use { page ->
                            val bmp = Bitmap.createBitmap(
                                (page.width * 1.5f).toInt().coerceAtLeast(1),
                                (page.height * 1.5f).toInt().coerceAtLeast(1),
                                Bitmap.Config.ARGB_8888
                            )
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            rendered.add(bmp)
                        }
                    }
                }
            }
            rendered
        }
    }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(pages) { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "PDF page",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
