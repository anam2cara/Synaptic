package com.synaptic.ai.ui.chat

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.synaptic.ai.SynapticApp
import com.synaptic.ai.tools.ShizukuHelper
import com.synaptic.ai.ui.SynapticColors
import com.synaptic.ai.ui.SynapticTheme
import com.synaptic.ai.ui.logcat.LogcatActivity
import com.synaptic.ai.ui.shell.ShellScreen
import com.synaptic.ai.ui.settings.SettingsScreen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import kotlinx.coroutines.launch

class ChatActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val demoMode = intent.getBooleanExtra(EXTRA_DEMO_MODE, false)
        setContent {
            SynapticTheme {
                com.synaptic.ai.ui.mockup.SynapticMockupScreen(viewModel = viewModel(), demoMode = demoMode)
            }
        }
    }
}

const val EXTRA_DEMO_MODE = "demoMode"

sealed class Screen(val label: String, val icon: ImageVector) {
    object Home : Screen("Home", Icons.Default.Home)
    object Chat : Screen("Chat", Icons.Default.ChatBubble)
    object Models : Screen("Models", Icons.Default.Memory)
    object Shell : Screen("Tools", Icons.Default.Build)
    object Settings : Screen("Settings", Icons.Default.Settings)
}

@Composable
fun LlmStatusBadge(viewModel: ChatViewModel, onClick: () -> Unit) {
    val info by viewModel.llmInfo.collectAsState()
    val uiState by viewModel.uiState.observeAsState(ChatViewModel.UiState.IDLE)
    val isLoading = uiState == ChatViewModel.UiState.LOADING_MODEL

    Surface(
        onClick = onClick,
        color = if (isLoading) SynapticColors.Surface3 else SynapticColors.Surface1,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, SynapticColors.Border2),
        modifier = Modifier.height(38.dp).padding(vertical = 2.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (isLoading) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = SynapticColors.Accent)
            } else {
                Icon(
                    imageVector = if (info?.useGpu == true) Icons.Default.Bolt else Icons.Default.Memory,
                    contentDescription = null,
                    tint = if (info == null) SynapticColors.Text3 else SynapticColors.Accent,
                    modifier = Modifier.size(15.dp)
                )
            }
            Text(
                text = info?.name?.substringAfterLast('/')?.removeSuffix(".gguf") ?: if (isLoading) "Loading model" else "Pilih model",
                color = SynapticColors.Text1,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(Icons.Default.KeyboardArrowDown, null, tint = SynapticColors.Text3, modifier = Modifier.size(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MainNavigation(viewModel: ChatViewModel = viewModel(), demoMode: Boolean = false) {
    var currentScreen by remember { mutableStateOf<Screen>(Screen.Home) }
    var importedModelsRevision by remember { mutableIntStateOf(0) }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    
    val modelPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            scope.launch {
                val fileName = it.lastPathSegment?.substringAfterLast('/') ?: "imported_model.gguf"
                val result = ImportModelHelper.importModel(context, it, fileName)
                
                result.onSuccess { path ->
                    importedModelsRevision++
                    Toast.makeText(context, "Model berhasil diimpor: ${File(path).name}", Toast.LENGTH_LONG).show()
                    viewModel.initModel() // Force reload after import
                }.onFailure { e ->
                    Toast.makeText(context, "Gagal impor: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val sessions by viewModel.sessionSummaries.observeAsState(emptyList())
    val isKeyboardVisible = WindowInsets.isImeVisible

    var sessionToRename by remember { mutableStateOf<String?>(null) }
    var newSessionName by remember { mutableStateOf("") }
    
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                ShizukuHelper.updateState()
                if (ShizukuHelper.isShizukuAvailable() && !ShizukuHelper.hasPermission()) {
                    ShizukuHelper.requestPermission()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    if (sessionToRename != null) {
        AlertDialog(
            onDismissRequest = { sessionToRename = null },
            title = { Text("Ubah Nama Chat", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = newSessionName,
                    onValueChange = { newSessionName = it },
                    placeholder = { Text("Masukkan nama baru...") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )
            },
            confirmButton = {
                Button(onClick = {
                    sessionToRename?.let { viewModel.renameSession(it, newSessionName) }
                    sessionToRename = null
                }) { Text("Simpan") }
            },
            dismissButton = {
                TextButton(onClick = { sessionToRename = null }) { Text("Batal") }
            }
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = MaterialTheme.colorScheme.surface,
                drawerShape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
                modifier = Modifier.width(300.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Spacer(Modifier.height(32.dp))
                    
                    Surface(
                        onClick = { 
                            viewModel.startNewSession()
                            currentScreen = Screen.Chat
                            scope.launch { drawerState.close() }
                        },
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                "Chat Baru", 
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }

                    Spacer(Modifier.height(24.dp))
                    Text(
                        "RIWAYAT", 
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp), 
                        fontSize = 12.sp, 
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (sessions.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("Belum ada riwayat", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(sessions, key = { it.sessionId }) { msg ->
                            var showMenu by remember { mutableStateOf(false) }
                            NavigationDrawerItem(
                                label = { 
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = msg.sessionTitle ?: msg.content, 
                                                fontSize = 14.sp, 
                                                maxLines = 1, 
                                                overflow = TextOverflow.Ellipsis, 
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                        IconButton(onClick = { showMenu = true }) {
                                            Icon(Icons.Default.MoreVert, null, modifier = Modifier.size(18.dp))
                                        }
                                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                            DropdownMenuItem(
                                                text = { Text("Ubah Nama") },
                                                onClick = { 
                                                    sessionToRename = msg.sessionId
                                                    newSessionName = msg.sessionTitle ?: msg.content
                                                    showMenu = false 
                                                },
                                                leadingIcon = { Icon(Icons.Default.Edit, null) }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Hapus") },
                                                onClick = { 
                                                    viewModel.deleteSession(msg.sessionId)
                                                    showMenu = false 
                                                },
                                                leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) }
                                            )
                                        }
                                    }
                                },
                                selected = false,
                                onClick = { 
                                    viewModel.loadSession(msg.sessionId)
                                    currentScreen = Screen.Chat
                                    scope.launch { drawerState.close() } 
                                },
                                icon = { Icon(Icons.AutoMirrored.Filled.Message, null, modifier = Modifier.size(20.dp)) },
                                shape = RoundedCornerShape(12.dp),
                                colors = NavigationDrawerItemDefaults.colors(
                                    unselectedContainerColor = Color.Transparent,
                                    selectedContainerColor = MaterialTheme.colorScheme.surfaceVariant
                                )
                            )
                        }
                    }
                }
                
            }
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (currentScreen == Screen.Home) "Synaptic" else currentScreen.label,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Black
                            )
                            if (currentScreen == Screen.Chat) {
                                Spacer(Modifier.width(12.dp))
                                LlmStatusBadge(viewModel) { currentScreen = Screen.Models }
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Default.Menu, contentDescription = "Menu")
                        }
                    },
                    actions = {
                        if (currentScreen == Screen.Chat) {
                            IconButton(onClick = { viewModel.startNewSession() }) {
                                Icon(Icons.Default.Edit, contentDescription = "New Chat")
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (!isKeyboardVisible) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 8.dp
                    ) {
                        NavigationBar(
                            containerColor = Color.Transparent,
                            modifier = Modifier.navigationBarsPadding().height(64.dp),
                            windowInsets = WindowInsets(0, 0, 0, 0)
                        ) {
                            listOf(Screen.Home, Screen.Chat, Screen.Models, Screen.Shell, Screen.Settings).forEach { screen ->
                                val selected = currentScreen == screen
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { currentScreen = screen },
                                    icon = {
                                        Icon(
                                            imageVector = screen.icon,
                                            contentDescription = null,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = screen.label,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                    )
                                )
                            }
                        }
                    }
                }
            }
        ) { padding ->
            Box(modifier = Modifier.padding(padding).fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                when (currentScreen) {
                    Screen.Home -> HomeScreen(
                        viewModel = viewModel,
                        onOpenModels = { currentScreen = Screen.Models }
                    )
                    Screen.Chat -> ChatScreen(viewModel, demoMode = demoMode)
                    Screen.Models -> ModelsScreen(
                        viewModel = viewModel,
                        onImportModel = { modelPicker.launch(arrayOf("*/*")) },
                        importRefreshKey = importedModelsRevision
                    )
                    Screen.Shell -> ShellScreen()
                    Screen.Settings -> SettingsScreen()
                }
            }
        }
    }
}
