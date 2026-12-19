package at.hannibal2.skyhanni.data

import at.hannibal2.skyhanni.SkyHanniMod
import at.hannibal2.skyhanni.api.event.HandleEvent
import at.hannibal2.skyhanni.config.ConfigFileType
import at.hannibal2.skyhanni.config.PlayerKeyedStorage
import at.hannibal2.skyhanni.config.ProfileKeyedStorage
import at.hannibal2.skyhanni.config.SackData
import at.hannibal2.skyhanni.config.StorageData
import at.hannibal2.skyhanni.config.storage.OrderedWaypointsRoutes
import at.hannibal2.skyhanni.config.storage.PlayerSpecificStorage
import at.hannibal2.skyhanni.config.storage.ProfileSpecificStorage
import at.hannibal2.skyhanni.data.model.TabWidget
import at.hannibal2.skyhanni.events.ConfigLoadEvent
import at.hannibal2.skyhanni.events.ProfileDataReadyEvent
import at.hannibal2.skyhanni.events.ProfileJoinEvent
import at.hannibal2.skyhanni.events.WidgetUpdateEvent
import at.hannibal2.skyhanni.skyhannimodule.SkyHanniModule
import at.hannibal2.skyhanni.test.command.ErrorManager
import at.hannibal2.skyhanni.utils.ChatUtils
import at.hannibal2.skyhanni.utils.DelayedRun
import at.hannibal2.skyhanni.utils.HypixelCommands
import at.hannibal2.skyhanni.utils.PlayerUtils
import at.hannibal2.skyhanni.utils.SimpleTimeMark
import at.hannibal2.skyhanni.utils.SkyBlockUtils
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

@SkyHanniModule
object ProfileStorageData {

    /** The active player and profile entry of one player keyed config file. */
    private class Scope<Player : ProfileKeyedStorage<Profile>, Profile : Any>(
        val fileType: ConfigFileType,
        private val root: () -> PlayerKeyedStorage<Player, Profile>,
        private val newPlayer: () -> Player,
        private val newProfile: () -> Profile,
    ) {
        var player: Player? = null
        var profile: Profile? = null

        fun loadPlayer(uuid: UUID) {
            player = root().players.getOrPut(uuid, newPlayer)
        }

        fun loadProfile(profileName: String) {
            profile = player?.profiles?.getOrPut(profileName, newProfile)
        }
    }

    private val featureScope = Scope(
        ConfigFileType.FEATURES,
        { SkyHanniMod.feature.storage },
        { PlayerSpecificStorage() },
        { ProfileSpecificStorage() },
    )
    private val sackScope = Scope(
        ConfigFileType.SACKS,
        { SkyHanniMod.sackData },
        { SackData.PlayerSpecific() },
        { SackData.ProfileSpecific() },
    )
    private val storageScope = Scope(
        ConfigFileType.STORAGE,
        { SkyHanniMod.storageData },
        { StorageData.PlayerSpecific() },
        { StorageData.ProfileSpecific() },
    )
    private val petScope = Scope(
        ConfigFileType.PETS,
        { SkyHanniMod.petData },
        { PetDataStorage.PlayerSpecific() },
        { PetDataStorage.ProfileSpecific() },
    )
    private val scopes = listOf(featureScope, sackScope, storageScope, petScope)

    var playerSpecific: PlayerSpecificStorage? by featureScope::player
    var profileSpecific: ProfileSpecificStorage? by featureScope::profile
    var sackProfiles: SackData.ProfileSpecific? by sackScope::profile
    var storageProfiles: StorageData.ProfileSpecific? by storageScope::profile
    var petProfiles: PetDataStorage.ProfileSpecific? by petScope::profile

    var loaded = false
    var repoReady = false
    private var firstLoad = true
    private var noTabListTime = SimpleTimeMark.farPast()

    private var hypixelDataLoaded = false

    var orderedWaypointsRoutes: OrderedWaypointsRoutes? = null

    @HandleEvent(priority = HandleEvent.HIGHEST)
    private fun onProfileJoin(event: ProfileJoinEvent) {
        val profileName = event.name
        if (playerSpecific == null) {
            DelayedRun.runDelayed(10.seconds) {
                workaroundIn10SecondsProfileStorage(profileName)
            }
            return
        }
        joinProfile(profileName)
    }

    private fun workaroundIn10SecondsProfileStorage(profileName: String) {
        println("workaroundIn10SecondsProfileStorage")
        if (playerSpecific == null) {
            ErrorManager.skyHanniError(
                "failed to load your profile data delayed ",
                "onHypixel" to SkyBlockUtils.onHypixel,
                "HypixelData.hypixelLive" to HypixelData.hypixelLive,
                "HypixelData.hypixelAlpha" to HypixelData.hypixelAlpha,
                "sidebarLinesFormatted" to ScoreboardData.sidebarLinesFormatted,
            )
        }
        joinProfile(profileName)
    }

    private fun joinProfile(profileName: String) {
        scopes.firstOrNull { it.player == null }?.let {
            ErrorManager.skyHanniError("${it.fileType.fileName} player storage is null in ProfileJoinEvent!")
        }
        if (orderedWaypointsRoutes == null) {
            ErrorManager.skyHanniError("orderedWaypointRoutes is null in ProfileJoinEvent!")
        }
        loadProfileSpecific(profileName)
        postConfigLoadEvent()
    }

    @HandleEvent
    private fun onWidgetUpdate(event: WidgetUpdateEvent) {
        if (!event.isWidget(TabWidget.PROFILE)) return
        noTabListTime = if (event.isClear()) SimpleTimeMark.now() else SimpleTimeMark.farPast()
    }

    @HandleEvent(onlyOnSkyblock = true)
    private fun onSecondPassed() {
        if (noTabListTime.isFarPast() || noTabListTime.passedSince() < 10.seconds) return

        playerSpecific?.let {
            // Do not try to load the data when Hypixel has not yet sent the profile loaded message
            if (it.multipleProfiles && !hypixelDataLoaded) return
        }

        noTabListTime = SimpleTimeMark.now()
        val foundSkyBlockTabList = TabWidget.AREA.isActive
        if (foundSkyBlockTabList) {
            if (HypixelData.profileName.isNotEmpty()) {
                ChatUtils.debug("Profile widget missing but we already got profile name, skipping warning")
                noTabListTime = SimpleTimeMark.farPast()
                return
            }
            ChatUtils.clickableChat(
                "§cCannot read profile name from tab list! Open /widget and make sure the Profile Widget " +
                    "is enabled and visible.",
                onClick = {
                    HypixelCommands.widget()
                },
                "§eClick to run /widget!",
                replaceSameMessage = true,
            )
        } else {
            ChatUtils.chat(
                "§cExtra Information from Tab list not found! " +
                    "Enable it: SkyBlock Menu ➜ Settings ➜ Personal ➜ User Interface ➜ Player List Info",
                replaceSameMessage = true,
            )
        }
    }

    private fun postConfigLoadEvent() {
        ConfigLoadEvent(firstLoad).post()
        firstLoad = false
    }

    private fun loadProfileSpecific(profileName: String) {
        noTabListTime = SimpleTimeMark.farPast()
        scopes.forEach { it.loadProfile(profileName) }
        loaded = true
        postConfigLoadEvent()
        if (repoReady) ProfileDataReadyEvent().post()
    }

    @HandleEvent
    private fun onHypixelApiJoin() {
        val playerUuid = PlayerUtils.getRawUuid()
        scopes.forEach { it.loadPlayer(playerUuid) }
        orderedWaypointsRoutes = SkyHanniMod.orderedWaypointsRoutesData
        postConfigLoadEvent()
    }

    @HandleEvent
    private fun onWorldChange() {
        hypixelDataLoaded = false
    }

    fun profileJoinMessage() {
        hypixelDataLoaded = true
        playerSpecific?.multipleProfiles = true
    }
}
