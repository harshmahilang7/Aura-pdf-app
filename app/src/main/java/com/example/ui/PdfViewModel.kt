package com.example.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppDatabase
import com.example.data.HistoryEntity
import com.example.data.HistoryRepository
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

sealed interface PdfUiState {
    object Idle : PdfUiState
    object Processing : PdfUiState
    data class Success(val message: String, val outputFile: File) : PdfUiState
    data class Error(val message: String) : PdfUiState
}

class PdfViewModel(application: Application) : AndroidViewModel(application) {
    private val db = AppDatabase.getDatabase(application)
    private val repository = HistoryRepository(db.historyDao())

    val historyState: StateFlow<List<HistoryEntity>> = repository.allHistory
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private val _uiState = MutableStateFlow<PdfUiState>(PdfUiState.Idle)
    val uiState: StateFlow<PdfUiState> = _uiState.asStateFlow()

    private val prefs = application.getSharedPreferences("aura_pdf_settings", Context.MODE_PRIVATE)
    
    // Theme Preference: "system", "light", "dark"
    private val _themePref = MutableStateFlow(prefs.getString("theme_pref", "system") ?: "system")
    val themePref: StateFlow<String> = _themePref.asStateFlow()
    
    // Auto-save: save split/merge directly to documents
    private val _autoSaveToGallery = MutableStateFlow(prefs.getBoolean("auto_save", true))
    val autoSaveToGallery: StateFlow<Boolean> = _autoSaveToGallery.asStateFlow()

    // Page rendering quality: "standard", "high"
    private val _renderQuality = MutableStateFlow(prefs.getString("render_quality", "standard") ?: "standard")
    val renderQuality: StateFlow<String> = _renderQuality.asStateFlow()

    fun setThemePref(pref: String) {
        _themePref.value = pref
        prefs.edit().putString("theme_pref", pref).apply()
    }
    
    fun setAutoSave(enabled: Boolean) {
        _autoSaveToGallery.value = enabled
        prefs.edit().putBoolean("auto_save", enabled).apply()
    }

    fun setRenderQuality(quality: String) {
        _renderQuality.value = quality
        prefs.edit().putString("render_quality", quality).apply()
    }

    fun toggleFavorite(entry: HistoryEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateFavorite(entry.id, !entry.isFavorite)
        }
    }

    fun resetState() {
        _uiState.value = PdfUiState.Idle
    }

    fun removePassword(fileUri: Uri, password: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = PdfUiState.Processing
            try {
                val context = getApplication<Application>()
                val resolver = context.contentResolver
                val originalName = getFileName(context, fileUri)
                
                resolver.openInputStream(fileUri).use { inputStream ->
                    if (inputStream == null) throw Exception("Failed to open source file")
                    val document = PDDocument.load(inputStream, password)
                    if (document.isEncrypted) {
                        document.setAllSecurityToBeRemoved(true)
                    }
                    val outName = "Decrypted_${System.currentTimeMillis()}_$originalName"
                    val outputDir = if (_autoSaveToGallery.value) {
                        context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                    } else {
                        context.cacheDir
                    }
                    val outputFile = File(outputDir, outName)
                    
                    FileOutputStream(outputFile).use { out ->
                        document.save(out)
                    }
                    document.close()
                    
                    val entry = HistoryEntity(
                        actionName = "Password Removed",
                        originalFileName = originalName,
                        outputFileName = outName,
                        outputFilePath = outputFile.absolutePath
                    )
                    repository.insert(entry)
                    
                    _uiState.value = PdfUiState.Success("Password removed successfully!", outputFile)
                }
            } catch (e: Exception) {
                _uiState.value = PdfUiState.Error(e.message ?: "Incorrect password or corrupted PDF file")
            }
        }
    }

    fun addPassword(fileUri: Uri, password: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = PdfUiState.Processing
            try {
                val context = getApplication<Application>()
                val resolver = context.contentResolver
                val originalName = getFileName(context, fileUri)
                
                resolver.openInputStream(fileUri).use { inputStream ->
                    if (inputStream == null) throw Exception("Failed to open source file")
                    val document = PDDocument.load(inputStream)
                    val ap = AccessPermission()
                    val spp = StandardProtectionPolicy(password, password, ap)
                    spp.encryptionKeyLength = 128
                    document.protect(spp)
                    
                    val outName = "Encrypted_${System.currentTimeMillis()}_$originalName"
                    val outputDir = if (_autoSaveToGallery.value) {
                        context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                    } else {
                        context.cacheDir
                    }
                    val outputFile = File(outputDir, outName)
                    
                    FileOutputStream(outputFile).use { out ->
                        document.save(out)
                    }
                    document.close()
                    
                    val entry = HistoryEntity(
                        actionName = "Password Added",
                        originalFileName = originalName,
                        outputFileName = outName,
                        outputFilePath = outputFile.absolutePath
                    )
                    repository.insert(entry)
                    
                    _uiState.value = PdfUiState.Success("Password added successfully!", outputFile)
                }
            } catch (e: Exception) {
                _uiState.value = PdfUiState.Error(e.message ?: "Failed to encrypt PDF")
            }
        }
    }

    fun mergePdfs(uris: List<Uri>) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = PdfUiState.Processing
            try {
                if (uris.size < 2) throw Exception("Please select at least 2 files to merge")
                val context = getApplication<Application>()
                val outName = "Merged_${System.currentTimeMillis()}.pdf"
                val outputDir = if (_autoSaveToGallery.value) {
                    context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                } else {
                    context.cacheDir
                }
                val outputFile = File(outputDir, outName)
                
                val merger = PDFMergerUtility()
                FileOutputStream(outputFile).use { outStream ->
                    merger.destinationStream = outStream
                    
                    val tempFiles = mutableListOf<File>()
                    for (uri in uris) {
                        val tempFile = File.createTempFile("merge_temp_", ".pdf", context.cacheDir)
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            tempFile.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                        tempFiles.add(tempFile)
                        merger.addSource(tempFile)
                    }
                    
                    merger.mergeDocuments(com.tom_roush.pdfbox.io.MemoryUsageSetting.setupMainMemoryOnly())
                    tempFiles.forEach { it.delete() }
                }
                
                val entry = HistoryEntity(
                    actionName = "Merged PDFs",
                    originalFileName = "${uris.size} PDFs",
                    outputFileName = outName,
                    outputFilePath = outputFile.absolutePath
                )
                repository.insert(entry)
                
                _uiState.value = PdfUiState.Success("PDFs merged successfully!", outputFile)
            } catch (e: Exception) {
                _uiState.value = PdfUiState.Error(e.message ?: "Failed to merge PDF files")
            }
        }
    }

    fun splitPdf(fileUri: Uri, startPage: Int, endPage: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = PdfUiState.Processing
            try {
                val context = getApplication<Application>()
                val originalName = getFileName(context, fileUri)
                
                context.contentResolver.openInputStream(fileUri).use { inputStream ->
                    if (inputStream == null) throw Exception("Failed to open source file")
                    val document = PDDocument.load(inputStream)
                    val totalPages = document.numberOfPages
                    
                    if (startPage < 1 || endPage > totalPages || startPage > endPage) {
                        document.close()
                        throw Exception("Invalid page range. Total pages: $totalPages")
                    }
                    
                    val newDoc = PDDocument()
                    for (i in (startPage - 1) until endPage) {
                        newDoc.addPage(document.getPage(i))
                    }
                    
                    val outName = "Split_${startPage}_to_${endPage}_${System.currentTimeMillis()}_$originalName"
                    val outputDir = if (_autoSaveToGallery.value) {
                        context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                    } else {
                        context.cacheDir
                    }
                    val outputFile = File(outputDir, outName)
                    
                    FileOutputStream(outputFile).use { outStream ->
                        newDoc.save(outStream)
                    }
                    newDoc.close()
                    document.close()
                    
                    val entry = HistoryEntity(
                        actionName = "Split PDF (p.$startPage-$endPage)",
                        originalFileName = originalName,
                        outputFileName = outName,
                        outputFilePath = outputFile.absolutePath
                    )
                    repository.insert(entry)
                    
                    _uiState.value = PdfUiState.Success("PDF split successfully!", outputFile)
                }
            } catch (e: Exception) {
                _uiState.value = PdfUiState.Error(e.message ?: "Failed to split PDF file")
            }
        }
    }

    fun imagesToPdf(imageUris: List<Uri>) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = PdfUiState.Processing
            try {
                if (imageUris.isEmpty()) throw Exception("No images selected")
                val context = getApplication<Application>()
                val document = PDDocument()
                
                for (uri in imageUris) {
                    val bitmap = context.contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it)
                    } ?: continue
                    
                    val page = PDPage(PDRectangle.A4)
                    document.addPage(page)
                    
                    val imageXObject = LosslessFactory.createFromImage(document, bitmap)
                    val contentStream = PDPageContentStream(document, page)
                    try {
                        val a4Width = PDRectangle.A4.width
                        val a4Height = PDRectangle.A4.height
                        val scale = Math.min(a4Width / bitmap.width, a4Height / bitmap.height)
                        val drawWidth = bitmap.width * scale
                        val drawHeight = bitmap.height * scale
                        val x = (a4Width - drawWidth) / 2
                        val y = (a4Height - drawHeight) / 2
                        
                        contentStream.drawImage(imageXObject, x, y, drawWidth, drawHeight)
                    } finally {
                        contentStream.close()
                    }
                    bitmap.recycle()
                }
                
                val outName = "Converted_${System.currentTimeMillis()}.pdf"
                val outputDir = if (_autoSaveToGallery.value) {
                    context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                } else {
                    context.cacheDir
                }
                val outputFile = File(outputDir, outName)
                
                FileOutputStream(outputFile).use { outStream ->
                    document.save(outStream)
                }
                document.close()
                
                val entry = HistoryEntity(
                    actionName = "Images to PDF",
                    originalFileName = "${imageUris.size} Images",
                    outputFileName = outName,
                    outputFilePath = outputFile.absolutePath
                )
                repository.insert(entry)
                
                _uiState.value = PdfUiState.Success("Images converted to PDF successfully!", outputFile)
            } catch (e: Exception) {
                _uiState.value = PdfUiState.Error(e.message ?: "Failed to convert images to PDF")
            }
        }
    }

    fun deleteHistory(entry: HistoryEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteById(entry.id)
            try {
                val file = File(entry.outputFilePath)
                if (file.exists()) {
                    file.delete()
                }
            } catch (e: Exception) {
                // Ignore file delete errors
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            repository.clearAll()
        }
    }

    fun getFileName(context: Context, uri: Uri): String {
        var result: String? = null
        if (uri.scheme == "content") {
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            try {
                if (cursor != null && cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) {
                        result = cursor.getString(index)
                    }
                }
            } finally {
                cursor?.close()
            }
        }
        if (result == null) {
            result = uri.path
            val cut = result?.lastIndexOf('/') ?: -1
            if (cut != -1) {
                result = result?.substring(cut + 1)
            }
        }
        return result ?: "document.pdf"
    }
}
