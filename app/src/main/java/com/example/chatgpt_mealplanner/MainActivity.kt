package com.example.chatgpt_mealplanner

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Inventory
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import javax.inject.Inject
import androidx.compose.runtime.collectAsState
import androidx.core.content.ContextCompat
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import com.example.chatgpt_mealplanner.feature.chat.ChatUiEvent
import com.example.chatgpt_mealplanner.feature.chat.ChatViewModel
import com.example.chatgpt_mealplanner.feature.chat.ui.ChatScreen
import com.example.chatgpt_mealplanner.feature.inventory.InventoryViewModel
import com.example.chatgpt_mealplanner.feature.inventory.ui.InventoryScreen
import com.example.chatgpt_mealplanner.feature.mealplanner.MealPlannerViewModel
import com.example.chatgpt_mealplanner.feature.mealplanner.ui.MealPlannerScreen
import com.example.chatgpt_mealplanner.feature.receipt.ReceiptScannerScreen
import com.example.chatgpt_mealplanner.feature.scanner.ScannerState
import com.example.chatgpt_mealplanner.feature.scanner.ScannerViewModel
import com.example.chatgpt_mealplanner.feature.scanner.ui.ScannerScreen
import com.example.chatgpt_mealplanner.feature.settings.SettingsScreen
import com.example.chatgpt_mealplanner.feature.shopping.ShoppingViewModel
import com.example.chatgpt_mealplanner.feature.shopping.ui.ShoppingScreen
import com.example.chatgpt_mealplanner.feature.spend.ReceiptSpendScreen
import com.example.chatgpt_mealplanner.ui.theme.ChatGPT_MealPlannerTheme
import com.example.chatgpt_mealplanner.core.notification.AppNotificationManager
import com.example.chatgpt_mealplanner.feature.mealplanner.MealPlannerUiEvent
import dagger.hilt.android.AndroidEntryPoint

import androidx.compose.material.icons.filled.Devices
import com.example.chatgpt_mealplanner.feature.household.HouseholdScreen
import com.example.chatgpt_mealplanner.feature.household.HouseholdViewModel
import com.example.chatgpt_mealplanner.feature.household.JoinHouseholdScreen
import com.example.chatgpt_mealplanner.feature.household.JoinHouseholdViewModel
import com.example.chatgpt_mealplanner.feature.household.PairDeviceScreen
import com.example.chatgpt_mealplanner.feature.household.PairDeviceViewModel

/** What to do in the chat when the user arrives there from another screen. */
sealed interface ChatLaunch {
    data class Send(val text: String) : ChatLaunch
    data class ScanRecipe(val title: String?) : ChatLaunch
    data class VideoText(val text: String, val frames: List<String>) : ChatLaunch
}

enum class Screen(val label: String) {
    CHAT("Assistant"),
    INVENTORY("Inventory"),
    MEAL_PLANNER("Planner"),
    SHOPPING("Shopping"),
    SCANNER("Scanner"),
    SETTINGS("Settings"),
    RECIPES("Saved recipes"),
    RECEIPT_SPEND("Shopping Spend"),
    HOUSEHOLD("Household Sync"),
    PAIR_DEVICE("Pair New Device"),
    JOIN_HOUSEHOLD("Join Household"),
    SUBSCRIPTION("Plan and usage")
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private companion object {
        const val FOREGROUND_SYNC_INTERVAL_MS = 30_000L
    }

    private data class NotificationRoute(val date: String?) {
        companion object {
            fun from(intent: android.content.Intent?): NotificationRoute? {
                val targetScreen = intent?.getStringExtra(AppNotificationManager.EXTRA_TARGET_SCREEN)
                val date = intent?.getStringExtra(AppNotificationManager.EXTRA_TARGET_DATE)
                return if (targetScreen == AppNotificationManager.TARGET_SCREEN_MEAL_PLANNER || date != null) NotificationRoute(date) else null
            }
        }
    }

    private val notificationRouteState = mutableStateOf<NotificationRoute?>(null)

    /** A web address shared to Pantry Pal from another app (a recipe video or page), waiting to be sent to the assistant. */
    private val sharedLinkState = mutableStateOf<String?>(null)

    /** A video shared to Pantry Pal or picked on the Recipes screen, waiting to be read. */
    private val recipeVideoState = mutableStateOf<android.net.Uri?>(null)

    private fun readSharedVideo(intent: android.content.Intent?) {
        if (intent?.action != android.content.Intent.ACTION_SEND || intent.type?.startsWith("video/") != true) return
        recipeVideoState.value = androidx.core.content.IntentCompat.getParcelableExtra(intent, android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java) ?: return
        intent.action = null
    }

    private fun readSharedLink(intent: android.content.Intent?) {
        if (intent?.action != android.content.Intent.ACTION_SEND || intent.type?.startsWith("text/") != true) return
        val text = intent.getStringExtra(android.content.Intent.EXTRA_TEXT) ?: return
        val link = Regex("""https?://\S+""").find(text)?.value ?: return
        sharedLinkState.value = link
        // Handled once: recreating the activity must not send it again.
        intent.action = null
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        notificationRouteState.value = NotificationRoute.from(intent)
        readSharedLink(intent)
        readSharedVideo(intent)
    }

    @Inject
    lateinit var hostController: com.example.chatgpt_mealplanner.core.sync.server.PantrySyncHostController

    @Inject
    lateinit var pairedDeviceRepository: com.example.chatgpt_mealplanner.core.sync.repository.PairedDeviceRepository

    @Inject
    lateinit var followerAiKeys: com.example.chatgpt_mealplanner.core.ai.provider.FollowerAiKeys

    @Inject
    lateinit var appRoleResolver: com.example.chatgpt_mealplanner.core.sync.AppRoleResolver

    @Inject
    lateinit var followerSyncScheduler: com.example.chatgpt_mealplanner.core.sync.follower.worker.FollowerSyncScheduler

    private val inAppUpdater by lazy(LazyThreadSafetyMode.NONE) { com.example.chatgpt_mealplanner.core.update.InAppUpdater(this) }

    /**
     * Joining or leaving a household changes where every screen reads its data from, but the view models were made when the
     * phone was in the other role and kept reading the old one: a new follower's pantry stayed empty until the app was
     * restarted. Clearing them and recreating the screen starts them again in the new role.
     */
    fun restartForRoleChange() {
        viewModelStore.clear()
        recreate()
    }

    override fun onResume() {
        super.onResume()
        inAppUpdater.check()
    }

    override fun onDestroy() {
        inAppUpdater.release()
        super.onDestroy()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Must be created before the activity starts: it registers for the update prompt's result.
        inAppUpdater
        notificationRouteState.value = NotificationRoute.from(intent)
        readSharedLink(intent)
        readSharedVideo(intent)
        // Household sync hosting (a foreground service with a notification) only runs once a device has been paired.
        lifecycleScope.launch {
            hostController.ensureHostStartedIfInUse(this@MainActivity) {
                pairedDeviceRepository.getAllDevices().any { it.status == com.example.chatgpt_mealplanner.core.database.entity.PairedDeviceStatus.ACTIVE }
            }
        }
        // A follower only hears about Main's changes when it asks, so while the app is on screen it asks every half minute
        // (a small request when nothing changed). In the background the hourly sync still applies.
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                while (true) {
                    if (appRoleResolver.isFollower()) {
                        runCatching { followerSyncScheduler.scheduleSyncWorkNonBlocking(applicationContext, "AUTO_SYNC") }
                    }
                    kotlinx.coroutines.delay(FOREGROUND_SYNC_INTERVAL_MS)
                }
            }
        }
        // A removed follower's AI key that could not be switched off earlier (offline) is switched off now.
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { followerAiKeys.retryPending() } }
        enableEdgeToEdge()
        com.example.chatgpt_mealplanner.ui.theme.AppThemeState.load(applicationContext)
        setContent {
            ChatGPT_MealPlannerTheme {
                if (inAppUpdater.readyToInstall.value) {
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { inAppUpdater.dismissPrompt() },
                        title = { androidx.compose.material3.Text("Update ready") },
                        text = { androidx.compose.material3.Text("A new version of Pantry Pal has been downloaded. Restart the app to use it.") },
                        confirmButton = {
                            androidx.compose.material3.TextButton(onClick = { inAppUpdater.install() }) { androidx.compose.material3.Text("Restart now") }
                        },
                        dismissButton = {
                            androidx.compose.material3.TextButton(onClick = { inAppUpdater.dismissPrompt() }) { androidx.compose.material3.Text("Later") }
                        }
                    )
                }
                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                    onResult = { }
                )
                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                var currentScreen by remember { mutableStateOf(if (notificationRouteState.value != null) Screen.MEAL_PLANNER else Screen.INVENTORY) }
                LaunchedEffect(notificationRouteState.value) {
                    if (notificationRouteState.value != null) currentScreen = Screen.MEAL_PLANNER
                }
                var scanPacketForKit by remember { mutableStateOf<String?>(null) }
                // Set once this phone has joined a household, so leaving the join screen by any route restarts its screens.
                var joinedHousehold by remember { mutableStateOf(false) }
                var chatLaunch by remember { mutableStateOf<ChatLaunch?>(null) }
                val sharedLink = sharedLinkState.value
                LaunchedEffect(sharedLink) {
                    if (sharedLink != null) {
                        chatLaunch = ChatLaunch.Send("Please read this recipe and save it to my recipes: $sharedLink")
                        currentScreen = Screen.CHAT
                        sharedLinkState.value = null
                    }
                }
                recipeVideoState.value?.let { video ->
                    com.example.chatgpt_mealplanner.feature.chat.ui.VideoReadDialog(
                        video = video,
                        onRead = { read ->
                            recipeVideoState.value = null
                            chatLaunch = ChatLaunch.VideoText(read.words, read.framesJpegBase64)
                            currentScreen = Screen.CHAT
                        },
                        onDismiss = { recipeVideoState.value = null }
                    )
                }
                /** Where Back goes from the screens opened from the top bar. */
                var returnScreen by remember { mutableStateOf(Screen.INVENTORY) }
                fun openFromTopBar(screen: Screen) {
                    if (currentScreen != Screen.SETTINGS && currentScreen != Screen.HOUSEHOLD && currentScreen != Screen.RECIPES && currentScreen != Screen.SUBSCRIPTION) returnScreen = currentScreen
                    currentScreen = screen
                }
                var lowStockItemToAdd by remember { mutableStateOf<com.example.chatgpt_mealplanner.core.model.InventoryItem?>(null) }
                var stapleToSetUp by remember { mutableStateOf<String?>(null) }
                var pendingRecipeDate by remember { mutableStateOf<String?>(null) }
                var mealChangeRequestForAi by remember { mutableStateOf<com.example.chatgpt_mealplanner.core.database.entity.MealChangeRequestEntity?>(null) }
                val isFollower = remember { appRoleResolver.isFollower() }
                if (isFollower && currentScreen == Screen.CHAT) {
                    currentScreen = Screen.INVENTORY
                }
                val scannerViewModel: ScannerViewModel = hiltViewModel()
                val scannerState by scannerViewModel.state.collectAsState()
                val scannerUserStores by scannerViewModel.userStores.collectAsState()
                val isConfirming = scannerState is ScannerState.Confirming

                val topBarTitle = when {
                    currentScreen == Screen.SCANNER && isConfirming -> "Confirm Product"
                    currentScreen == Screen.SCANNER -> "Scan Barcode"
                    else -> currentScreen.label
                }

                val onBackClick: (() -> Unit)? = when {
                    currentScreen == Screen.SCANNER && isConfirming -> {
                        { scannerViewModel.onEvent(com.example.chatgpt_mealplanner.feature.scanner.ScannerUiEvent.ScanAnother) }
                    }
                    currentScreen == Screen.PAIR_DEVICE || currentScreen == Screen.JOIN_HOUSEHOLD -> {
                        { if (joinedHousehold) restartForRoleChange() else currentScreen = Screen.HOUSEHOLD }
                    }
                    currentScreen == Screen.SETTINGS || currentScreen == Screen.HOUSEHOLD || currentScreen == Screen.RECIPES || currentScreen == Screen.SUBSCRIPTION -> {
                        { currentScreen = returnScreen }
                    }
                    currentScreen == Screen.SCANNER -> {
                        { currentScreen = Screen.INVENTORY }
                    }
                    else -> null
                }

                // The back swipe/button does what the top bar's arrow does; from any other tab it goes Home (Inventory) first,
                // and only from Home does it leave the app.
                BackHandler(enabled = onBackClick != null || currentScreen != Screen.INVENTORY) {
                    if (onBackClick != null) onBackClick() else currentScreen = Screen.INVENTORY
                }

                val planViewModel: com.example.chatgpt_mealplanner.feature.subscription.SubscriptionViewModel = hiltViewModel()
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text(topBarTitle) },
                            navigationIcon = {
                                if (onBackClick != null) {
                                    IconButton(onClick = onBackClick) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.ArrowBack,
                                            contentDescription = "Back"
                                        )
                                    }
                                }
                            },
                            actions = {
                                if (currentScreen != Screen.SUBSCRIPTION) {
                                    val planUsage by planViewModel.usage.collectAsState()
                                    androidx.compose.material3.TextButton(onClick = { openFromTopBar(Screen.SUBSCRIPTION) }) {
                                        Text(if (planUsage.tier == com.example.chatgpt_mealplanner.core.quota.UsageTier.FREE) "Upgrade" else "My plan")
                                    }
                                }
                                var showMore by remember { mutableStateOf(false) }
                                val canOpenRecipes = currentScreen != Screen.RECIPES && !isFollower
                                val canOpenHousehold = currentScreen != Screen.HOUSEHOLD
                                if (canOpenRecipes || canOpenHousehold) {
                                    Box {
                                        IconButton(onClick = { showMore = true }) {
                                            Icon(Icons.Default.MoreVert, contentDescription = "More")
                                        }
                                        DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                                            if (canOpenRecipes) {
                                                DropdownMenuItem(
                                                    text = { Text("Saved recipes") },
                                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                                                    onClick = { showMore = false; openFromTopBar(Screen.RECIPES) }
                                                )
                                            }
                                            if (canOpenHousehold) {
                                                DropdownMenuItem(
                                                    text = { Text("Household sync") },
                                                    leadingIcon = { Icon(Icons.Default.Devices, contentDescription = null) },
                                                    onClick = { showMore = false; openFromTopBar(Screen.HOUSEHOLD) }
                                                )
                                            }
                                        }
                                    }
                                }
                                if (currentScreen != Screen.SETTINGS) {
                                    IconButton(onClick = { openFromTopBar(Screen.SETTINGS) }) {
                                        Icon(
                                            Icons.Default.Settings,
                                            contentDescription = "Settings"
                                        )
                                    }
                                }
                            }
                        )
                    },
                    bottomBar = {
                        ShortNavigationBar {
                            if (!isFollower) {
                                ShortNavigationBarItem(
                                    selected = currentScreen == Screen.CHAT,
                                    onClick = { currentScreen = Screen.CHAT },
                                    icon = { Icon(Icons.Default.AutoAwesome, contentDescription = "Assistant") },
                                    label = { Text("Assistant") }
                                )
                            }
                            ShortNavigationBarItem(
                                selected = currentScreen == Screen.INVENTORY,
                                onClick = { currentScreen = Screen.INVENTORY },
                                icon = { Icon(Icons.Default.Inventory, contentDescription = "Inventory") },
                                label = { Text("Inventory") }
                            )
                            ShortNavigationBarItem(
                                selected = currentScreen == Screen.MEAL_PLANNER,
                                onClick = { currentScreen = Screen.MEAL_PLANNER },
                                icon = { Icon(Icons.Default.CalendarMonth, contentDescription = "Planner") },
                                label = { Text("Planner") }
                            )
                            ShortNavigationBarItem(
                                selected = currentScreen == Screen.SHOPPING,
                                onClick = { currentScreen = Screen.SHOPPING },
                                icon = { Icon(Icons.Default.ShoppingCart, contentDescription = "Shopping") },
                                label = { Text("Shopping") }
                            )
                            ShortNavigationBarItem(
                                selected = currentScreen == Screen.RECEIPT_SPEND,
                                onClick = { currentScreen = Screen.RECEIPT_SPEND },
                                icon = { Icon(Icons.Default.Receipt, contentDescription = "Spend") },
                                label = { Text("Spend") }
                            )
                        }
                    }
                ) { innerPadding ->
                    // On tablets and desktop windows keep the content in a comfortable centred column instead of stretching edge to edge.
                    Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                    when (currentScreen) {
                        Screen.CHAT -> {
                            val chatViewModel: ChatViewModel = hiltViewModel()
                            LaunchedEffect(mealChangeRequestForAi, chatViewModel) {
                                mealChangeRequestForAi?.let { request ->
                                    chatViewModel.prepareMealChangeRequest(request)
                                    mealChangeRequestForAi = null
                                }
                            }
                            LaunchedEffect(scanPacketForKit, chatViewModel) {
                                scanPacketForKit?.let { kit ->
                                    chatViewModel.onEvent(ChatUiEvent.OpenPacketScan(kit))
                                    scanPacketForKit = null
                                }
                            }
                            LaunchedEffect(chatLaunch, chatViewModel) {
                                chatLaunch?.let { launch ->
                                    when (launch) {
                                        is ChatLaunch.Send -> chatViewModel.onEvent(ChatUiEvent.SendText(launch.text))
                                        is ChatLaunch.ScanRecipe -> chatViewModel.onEvent(ChatUiEvent.OpenRecipeScan(launch.title))
                                        is ChatLaunch.VideoText -> chatViewModel.onEvent(ChatUiEvent.SendVideoText(launch.text, launch.frames))
                                    }
                                    chatLaunch = null
                                }
                            }
                            val state by chatViewModel.uiState.collectAsState()
                            val chatUsage by chatViewModel.usage.collectAsState()
                            ChatScreen(
                                uiState = state,
                                onEvent = chatViewModel::onEvent,
                                innerPadding = innerPadding,
                                onOpenRecipes = { openFromTopBar(Screen.RECIPES) },
                                usage = chatUsage,
                                onOpenPlans = { openFromTopBar(Screen.SUBSCRIPTION) }
                            )
                        }

                        Screen.INVENTORY -> {
                            val inventoryViewModel: InventoryViewModel = hiltViewModel()
                            val state by inventoryViewModel.uiState.collectAsState()
                            val inventoryUsage by inventoryViewModel.usage.collectAsState()
                            InventoryScreen(
                                state = state,
                                onEvent = inventoryViewModel::onEvent,
                                onScanBarcodeClicked = { currentScreen = Screen.SCANNER },
                                onOpenAssistant = { kit -> scanPacketForKit = kit; currentScreen = Screen.CHAT },
                                onSearchProducts = inventoryViewModel::searchProductsByName,
                                usage = inventoryUsage,
                                onOpenPlans = { openFromTopBar(Screen.SUBSCRIPTION) },
                                modifier = Modifier.padding(innerPadding),
                                onSetUpStaple = if (isFollower) null else { itemId ->
                                    stapleToSetUp = itemId
                                    currentScreen = Screen.SHOPPING
                                },
                                onAddLowStockToShopping = if (isFollower) null else { item ->
                                    lowStockItemToAdd = item
                                    currentScreen = Screen.SHOPPING
                                }
                            )
                        }

                        Screen.MEAL_PLANNER -> {
                            val mealPlannerViewModel: MealPlannerViewModel = hiltViewModel()
                            LaunchedEffect(notificationRouteState.value) {
                                notificationRouteState.value?.date?.let { date ->
                                    mealPlannerViewModel.onEvent(MealPlannerUiEvent.SelectDate(date))
                                }
                                notificationRouteState.value = null
                            }
                            LaunchedEffect(pendingRecipeDate) {
                                pendingRecipeDate?.let { date ->
                                    mealPlannerViewModel.onEvent(MealPlannerUiEvent.SelectDate(date))
                                }
                                pendingRecipeDate = null
                            }
                            val state by mealPlannerViewModel.uiState.collectAsState()
                            MealPlannerScreen(
                                uiState = state,
                                onEvent = mealPlannerViewModel::onEvent,
                                modifier = Modifier.padding(innerPadding),
                                onAdjustWithAiRequest = { request ->
                                    mealChangeRequestForAi = request
                                    currentScreen = Screen.CHAT
                                }
                            )
                        }

                        Screen.SHOPPING -> {
                            val shoppingViewModel: ShoppingViewModel = hiltViewModel()
                            LaunchedEffect(stapleToSetUp, shoppingViewModel) {
                                stapleToSetUp?.let { itemId ->
                                    shoppingViewModel.onEvent(com.example.chatgpt_mealplanner.feature.shopping.ShoppingUiEvent.SetUpStapleForItem(itemId))
                                    stapleToSetUp = null
                                }
                            }
                            LaunchedEffect(lowStockItemToAdd, shoppingViewModel) {
                                lowStockItemToAdd?.let { item ->
                                    shoppingViewModel.onEvent(com.example.chatgpt_mealplanner.feature.shopping.ShoppingUiEvent.RequestLowStockShortcut(item))
                                    lowStockItemToAdd = null
                                }
                            }
                            val state by shoppingViewModel.uiState.collectAsState()
                            val syncViewModel: InventoryViewModel = hiltViewModel()
                            val syncState by syncViewModel.uiState.collectAsState()
                            ShoppingScreen(
                                syncBar = {
                                    val st = syncState.followerSyncStatus
                                    if (syncState.isFollowerPaired && st != null) {
                                        com.example.chatgpt_mealplanner.feature.inventory.ui.FollowerSyncStatusCard(
                                            status = st,
                                            onSyncNowClicked = { syncViewModel.onEvent(com.example.chatgpt_mealplanner.feature.inventory.InventoryUiEvent.TriggerManualSync) }
                                        )
                                    }
                                },
                                uiState = state,
                                onEvent = shoppingViewModel::onEvent,
                                modifier = Modifier.padding(innerPadding),
                                onOpenMeal = { _, mealDate ->
                                    pendingRecipeDate = mealDate
                                    shoppingViewModel.onEvent(com.example.chatgpt_mealplanner.feature.shopping.ShoppingUiEvent.SelectItemDetail(null))
                                    currentScreen = Screen.MEAL_PLANNER
                                }
                            )
                        }

                        Screen.SCANNER -> {
                            ScannerScreen(
                                state = scannerState,
                                userStores = scannerUserStores,
                                onEvent = scannerViewModel::onEvent,
                                onNavigateBack = { currentScreen = Screen.INVENTORY },
                                onOpenAssistant = { kit -> scanPacketForKit = kit; currentScreen = Screen.CHAT },
                                modifier = Modifier.padding(innerPadding)
                            )
                        }

                        Screen.RECIPES -> {
                            com.example.chatgpt_mealplanner.feature.recipes.RecipesScreen(
                                onAddFromLink = { url -> chatLaunch = ChatLaunch.Send("Please read this recipe and save it to my recipes: $url"); currentScreen = Screen.CHAT },
                                onAddFromPhoto = { chatLaunch = ChatLaunch.ScanRecipe(null); currentScreen = Screen.CHAT },
                                onAddFromVideo = { video -> recipeVideoState.value = video },
                                onRescanPhoto = { title -> chatLaunch = ChatLaunch.ScanRecipe(title); currentScreen = Screen.CHAT },
                                onPlanThis = { title -> chatLaunch = ChatLaunch.Send("Please plan a meal using my saved recipe \"$title\"."); currentScreen = Screen.CHAT },
                                onRescanLink = { title, url -> chatLaunch = ChatLaunch.Send("Please read this page again and update my saved recipe \"$title\": $url"); currentScreen = Screen.CHAT },
                                modifier = Modifier.padding(innerPadding)
                            )
                        }

                        Screen.SETTINGS -> {
                            SettingsScreen(
                                modifier = Modifier.padding(innerPadding),
                                onOpenPlans = { currentScreen = Screen.SUBSCRIPTION }
                            )
                        }

                        Screen.SUBSCRIPTION -> {
                            com.example.chatgpt_mealplanner.feature.subscription.SubscriptionScreen(
                                modifier = Modifier.padding(innerPadding)
                            )
                        }

                        Screen.RECEIPT_SPEND -> {
                            ReceiptSpendScreen(
                                modifier = Modifier.padding(innerPadding)
                            )
                        }

                        Screen.HOUSEHOLD -> {
                            val householdViewModel: HouseholdViewModel = hiltViewModel()
                            val state by householdViewModel.uiState.collectAsState()
                            LaunchedEffect(state.leftHousehold) { if (state.leftHousehold) restartForRoleChange() }
                            // A phone pairing or syncing changes what this shows, and the view model outlives the screen: keep it current.
                            LaunchedEffect(Unit) {
                                while (true) {
                                    householdViewModel.loadHouseholdInfo(showSpinner = false)
                                    kotlinx.coroutines.delay(3000L)
                                }
                            }
                            HouseholdScreen(
                                uiState = state,
                                onPairNewDeviceClicked = { currentScreen = Screen.PAIR_DEVICE },
                                onJoinHouseholdClicked = { currentScreen = Screen.JOIN_HOUSEHOLD },
                                onRequestRevocation = householdViewModel::requestRevocationConfirmation,
                                onConfirmRevocation = householdViewModel::confirmRevocation,
                                onCancelRevocation = householdViewModel::cancelRevocation,
                                onSyncNowClicked = householdViewModel::triggerSyncNow,
                                onLeaveHousehold = householdViewModel::leaveHousehold,
                                onRequestRemoval = householdViewModel::requestRemoval,
                                onConfirmRemoval = householdViewModel::confirmRemoval,
                                onCancelRemoval = householdViewModel::cancelRemoval,
                                onReauthorizeDevice = householdViewModel::createReauthorizationInvitation,
                                onDismissReauthorizationDialog = householdViewModel::dismissReauthorizationDialog,
                                onResolveConflictKeepMain = householdViewModel::resolveConflictKeepMain,
                                onResolveConflictApplyFollower = householdViewModel::resolveConflictApplyFollower,
                                onApprovePendingDiscard = householdViewModel::approvePendingDiscard,
                                onRejectPendingDiscard = householdViewModel::rejectPendingDiscard,
                                modifier = Modifier.padding(innerPadding)
                            )
                        }

                        Screen.PAIR_DEVICE -> {
                            val pairViewModel: PairDeviceViewModel = hiltViewModel()
                            val state by pairViewModel.uiState.collectAsState()
                            // The view model outlives this screen, so stop hosting explicitly when the screen is left with nothing paired.
                            androidx.compose.runtime.DisposableEffect(Unit) {
                                pairViewModel.onScreenEntered()
                                onDispose { pairViewModel.onScreenLeft() }
                            }
                            PairDeviceScreen(
                                uiState = state,
                                onGenerateNewCodeClicked = { pairViewModel.generateInvitation() },
                                onCancelClicked = { currentScreen = Screen.HOUSEHOLD },
                                onDoneClicked = { currentScreen = Screen.HOUSEHOLD },
                                modifier = Modifier.padding(innerPadding)
                            )
                        }

                        Screen.JOIN_HOUSEHOLD -> {
                            val joinViewModel: JoinHouseholdViewModel = hiltViewModel()
                            val state by joinViewModel.uiState.collectAsState()
                            LaunchedEffect(Unit) { joinViewModel.onScreenEntered() }
                            LaunchedEffect(state.state) {
                                joinedHousehold = state.state is com.example.chatgpt_mealplanner.feature.household.JoinHouseholdState.Success
                            }
                            JoinHouseholdScreen(
                                uiState = state,
                                onQrScanned = { joinViewModel.onQrCodeScanned(it) },
                                onRetryClicked = { joinViewModel.retryScan() },
                                onDoneClicked = {
                                    if (joinedHousehold) restartForRoleChange() else currentScreen = Screen.HOUSEHOLD
                                },
                                modifier = Modifier.padding(innerPadding)
                            )
                        }
                    }
                    } // widthIn
                    } // centre
                }
            }
        }
    }
}
