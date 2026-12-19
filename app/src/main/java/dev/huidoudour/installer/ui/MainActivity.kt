package dev.huidoudour.installer.ui

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.huidoudour.icons.R as IconRes
import dev.huidoudour.installer.R
import dev.huidoudour.installer.ui.changelog.ChangelogScreen
import dev.huidoudour.installer.ui.components.PredictiveBackPage
import dev.huidoudour.installer.ui.installer.InstallerScreen
import dev.huidoudour.installer.ui.lab.AdvancedSettingsScreen
import dev.huidoudour.installer.ui.lab.ExperimentalScreen
import dev.huidoudour.installer.ui.lab.InstallFlagsScreen
import dev.huidoudour.installer.ui.licenses.LicensesScreen
import dev.huidoudour.installer.ui.logs.LogsScreen
import dev.huidoudour.installer.ui.me.MeScreen
import dev.huidoudour.installer.ui.settings.InstallSettingsScreen
import dev.huidoudour.installer.ui.settings.SettingsScreen
import dev.huidoudour.installer.ui.theme.AppTheme
import dev.huidoudour.installer.util.LanguageManager
import dev.huidoudour.installer.util.ThemeManager
import dev.huidoudour.terminal.ShellScreen
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyUserThemePreference(this)
        LanguageManager.applyUserLanguagePreference(this)

        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)

        setContent {
            AppTheme {
                MainScreen()
            }
        }
    }
}

data class BottomNavItemData(
    val route: String,
    val titleResId: Int,
    val icon: ImageVector
)

private enum class OverlayPage {
    Advanced,
    Experimental,
    InstallFlags,
    Me,
    Changelog,
    Licenses,
    InstallSettings,
}

/** 叠加页面栈的保存器：仅保存枚举名，恢复时忽略已不存在的页面。 */
private val OverlayStackSaver = listSaver<MutableList<OverlayPage>, String>(
    save = { stack -> stack.map { it.name } },
    restore = { names ->
        names.mapNotNull { name ->
            OverlayPage.entries.firstOrNull { it.name == name }
        }.toMutableStateList()
    },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainScreen() {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    // 叠加页面使用栈式管理：子页面压在父页面之上，返回时只需弹出栈顶，
    // 父页面始终保留在下方，预测性返回会直接揭开父页面而不是底层设置页。
    val overlayStack = rememberSaveable(saver = OverlayStackSaver) {
        mutableStateListOf<OverlayPage>()
    }
    // 仅用于触发新页面的入场动画：入栈时自增，出栈时保持不变。
    var overlayPushTick by remember { mutableIntStateOf(0) }
    // 每层页面自己的遮罩强度（1 = 常态压暗，0 = 完全揭开），由该层 PredictiveBackPage 上报：
    // 手势期间恒为 1，只有真正松手确认返回后才淡到 0。每一层只压暗它下方的那一层。
    val overlayScrims = remember { mutableStateMapOf<OverlayPage, Float>() }
    val overlayEnterProgress = remember { Animatable(0f) }

    LaunchedEffect(overlayPushTick) {
        if (overlayStack.isNotEmpty()) {
            overlayEnterProgress.snapTo(0f)
            overlayEnterProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = 500,
                    easing = LabEnterEasing
                )
            )
        } else {
            overlayEnterProgress.snapTo(0f)
        }
    }

    // 入栈：只有真正打开新页面时才重放入场动画。重复点击同一个入口不再叠加页面。
    val pushOverlay: (OverlayPage) -> Unit = { page ->
        if (overlayStack.lastOrNull() != page) {
            overlayScrims[page] = 1f
            overlayStack.add(page)
            overlayPushTick++
        }
    }

    // 出栈：父页面已经完整显示在下方，不再触发放开动画，避免「先露出设置页再进入父页面」。
    val popOverlay: () -> Unit = {
        if (overlayStack.isNotEmpty()) {
            overlayScrims.remove(overlayStack.removeAt(overlayStack.lastIndex))
        }
    }

    val bottomNavItems = listOf(
        BottomNavItemData(Screen.Home.route, R.string.title_home, ImageVector.vectorResource(IconRes.drawable.ic_butterfly)),
        BottomNavItemData(Screen.Shell.route, R.string.title_shell, ImageVector.vectorResource(IconRes.drawable.ic_terminal)),
        BottomNavItemData(Screen.Logs.route, R.string.title_notifications, ImageVector.vectorResource(IconRes.drawable.ic_logs)),
        BottomNavItemData(Screen.Settings.route, R.string.title_settings, ImageVector.vectorResource(IconRes.drawable.ic_settings))
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            // 下层页面保持静止：叠加页面打开/返回时都不位移、不缩放、不淡入。
            // 只由上面那层遮罩负责“压暗 / 揭开”，返回到的页面就是「直接显示」。
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.statusBars,
            bottomBar = {
                if (!WindowInsets.isImeVisible) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = 3.dp
                    ) {
                        bottomNavItems.forEach { item ->
                            val selected = currentDestination?.hierarchy?.any { it.route == item.route } == true
                            NavigationBarItem(
                                icon = { Icon(item.icon, contentDescription = null) },
                                label = { Text(stringResource(item.titleResId)) },
                                selected = selected,
                                onClick = {
                                    navController.navigate(item.route) {
                                        // 底部导航是平级切换：切走时把回退栈整个清空（状态存起来以便恢复），
                                        // 这样在任何 tab 上返回都是「退出到桌面」，而不是退回安装页。
                                        popUpTo(navController.graph.id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer
                                )
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = Screen.Home.route,
                modifier = Modifier.padding(innerPadding),
                // 显式声明纯淡入淡出转场：底部导航各页面间不要缩放/位移效果。
                enterTransition = { fadeIn(animationSpec = tween(220)) },
                exitTransition = { fadeOut(animationSpec = tween(220)) },
                popEnterTransition = { fadeIn(animationSpec = tween(220)) },
                popExitTransition = { fadeOut(animationSpec = tween(220)) }
            ) {
                composable(Screen.Home.route) {
                    InstallerScreen(
                    )
                }
                composable(Screen.Shell.route) {
                    ShellScreen()
                }
                composable(Screen.Logs.route) {
                    LogsScreen()
                }
                composable(Screen.Settings.route) {
                    SettingsScreen(
                        onNavigateToMe = {
                            pushOverlay(OverlayPage.Me)
                        },
                        onNavigateToChangelog = {
                            pushOverlay(OverlayPage.Changelog)
                        },
                        onNavigateToLicenses = {
                            pushOverlay(OverlayPage.Licenses)
                        },
                        onNavigateToAdvanced = {
                            pushOverlay(OverlayPage.Advanced)
                        },
                        onNavigateToExperimental = {
                            pushOverlay(OverlayPage.Experimental)
                        },
                        onNavigateToInstallSettings = {
                            pushOverlay(OverlayPage.InstallSettings)
                        }
                    )
                }
            }
        }

        // 这里**不**注册返回处理器：底部导航是平级页面，回退栈由上面的 popUpTo(graph.id) 保持为 1，
        // NavHost 自带的返回回调因此处于禁用状态，系统返回（手势/按键）会直接结束 Activity
        // → 退到桌面。不会出现「先播放系统缩放预览、再退回安装页」的组合效果。
        // 叠加页面打开时不在此处拦截，由叠加页面自己的预测性返回接管：一次返回只关闭子页面。

        if (overlayStack.isNotEmpty()) {
            // 逐层绘制：每一层先绘制自己的遮罩，再绘制页面。
            // 这样遮罩压暗的始终是「紧邻下方」的那一层（主界面或父页面），
            // 子页面预测性返回时父页面会带着同样的压暗效果被揭开。
            overlayStack.forEachIndexed { index, page ->
                // 用 key(page) 固定每层页面的组合身份，避免栈内页面增删时状态错位复用；
                // 同时只让栈顶页面启用返回手势处理器（backGestureEnabled = isTop），
                // 避免多个 PredictiveBackHandler 同时 enabled 时手势被分发/取消异常。
                key(page) {
                    val isTop = index == overlayStack.lastIndex
                    val enterProgress = if (isTop) overlayEnterProgress.value else 1f
                    val scrim = (overlayScrims[page] ?: 1f).coerceIn(0f, 1f)

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                // 进场时随入场进度压暗；返回时由该层自己上报 —— 手势期间恒为 1，
                                // 只有真正松手确认返回后才淡到 0。
                                alpha = 0.5f * enterProgress * scrim
                            }
                            .background(Color.Black)
                    )

                    val onScrimChange: (Float) -> Unit = { value ->
                        overlayScrims[page] = value
                    }

                    when (page) {
                        OverlayPage.Advanced -> AdvancedSettingsScreen(
                            enterProgress = enterProgress,
                            onScrimChange = onScrimChange,
                            onBack = popOverlay,
                            backGestureEnabled = isTop
                        )

                        OverlayPage.Experimental -> ExperimentalScreen(
                            enterProgress = enterProgress,
                            onScrimChange = onScrimChange,
                            onBack = popOverlay,
                            backGestureEnabled = isTop,
                            onNavigateToInstallFlags = {
                                pushOverlay(OverlayPage.InstallFlags)
                            }
                        )

                        OverlayPage.InstallFlags -> InstallFlagsScreen(
                            enterProgress = enterProgress,
                            onScrimChange = onScrimChange,
                            onBack = popOverlay,
                            backGestureEnabled = isTop
                        )

                        OverlayPage.Me -> PredictiveBackPage(
                            enterProgress = enterProgress,
                            onScrimChange = onScrimChange,
                            onBack = popOverlay,
                            backGestureEnabled = isTop
                        ) {
                            MeScreen()
                        }

                        OverlayPage.Changelog -> PredictiveBackPage(
                            enterProgress = enterProgress,
                            onScrimChange = onScrimChange,
                            onBack = popOverlay,
                            backGestureEnabled = isTop
                        ) { requestBack ->
                            ChangelogScreen(onNavigateBack = requestBack)
                        }

                        OverlayPage.Licenses -> PredictiveBackPage(
                            enterProgress = enterProgress,
                            onScrimChange = onScrimChange,
                            onBack = popOverlay,
                            backGestureEnabled = isTop
                        ) { requestBack ->
                            LicensesScreen(onBack = requestBack)
                        }

                        OverlayPage.InstallSettings -> PredictiveBackPage(
                            enterProgress = enterProgress,
                            onScrimChange = onScrimChange,
                            onBack = popOverlay,
                            backGestureEnabled = isTop
                        ) { requestBack ->
                            InstallSettingsScreen(onBack = requestBack)
                        }
                    }
                }
            }
        }
    }
}

/** 与参考项目 MiuixDefault 相同的 500ms 程序化入场缓动。 */
private val LabEnterEasing = Easing { fraction ->
    val response = 0.8
    val damping = 0.95
    val omega = 2.0 * PI / response
    val stiffness = omega * omega
    val dampingCoefficient = damping * 4.0 * PI / response
    val decayRate = -dampingCoefficient / 2.0
    val dampedFrequency = sqrt(4.0 * stiffness - dampingCoefficient * dampingCoefficient) / 2.0
    val phase = decayRate / dampedFrequency
    val time = fraction.toDouble()
    (exp(decayRate * time) * (-cos(dampedFrequency * time) + phase * sin(dampedFrequency * time)) + 1.0).toFloat()
}
