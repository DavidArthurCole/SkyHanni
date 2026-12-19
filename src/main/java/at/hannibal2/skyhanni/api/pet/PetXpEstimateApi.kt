package at.hannibal2.skyhanni.api.pet

import at.hannibal2.skyhanni.api.event.HandleEvent
import at.hannibal2.skyhanni.config.ConfigUpdaterMigrator.ConfigFixEvent
import at.hannibal2.skyhanni.data.Perk
import at.hannibal2.skyhanni.data.PetData
import at.hannibal2.skyhanni.data.ProfileStorageData
import at.hannibal2.skyhanni.data.model.SkyblockStat
import at.hannibal2.skyhanni.events.AccessoryBagUpdateEvent
import at.hannibal2.skyhanni.events.OwnInventoryItemUpdateEvent
import at.hannibal2.skyhanni.events.ProfileJoinEvent
import at.hannibal2.skyhanni.events.SkillExpGainEvent
import at.hannibal2.skyhanni.events.chat.SkyHanniChatEvent
import at.hannibal2.skyhanni.features.inventory.attribute.AttributeShardsData
import at.hannibal2.skyhanni.features.skillprogress.SkillType
import at.hannibal2.skyhanni.features.skillprogress.SkillUtil.getSkillInfo
import at.hannibal2.skyhanni.skyhannimodule.SkyHanniModule
import at.hannibal2.skyhanni.utils.InventoryUtils
import at.hannibal2.skyhanni.utils.ItemUtils.getCleanLore
import at.hannibal2.skyhanni.utils.ItemUtils.getInternalNameOrNull
import at.hannibal2.skyhanni.utils.NeuInternalName
import at.hannibal2.skyhanni.utils.NeuInternalName.Companion.toInternalName
import at.hannibal2.skyhanni.utils.NumberUtil.formatDouble
import at.hannibal2.skyhanni.utils.PetUtils
import at.hannibal2.skyhanni.utils.RegexUtils.firstMatcher
import at.hannibal2.skyhanni.utils.RegexUtils.matchMatcher
import at.hannibal2.skyhanni.utils.SafeItemStack
import at.hannibal2.skyhanni.utils.SimpleTimeMark
import at.hannibal2.skyhanni.utils.StringUtils.removeColor
import at.hannibal2.skyhanni.utils.StringUtils.removeResets
import at.hannibal2.skyhanni.utils.repopatterns.RepoPattern
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@SkyHanniModule
object PetXpEstimateApi {

    private val patternGroup = RepoPattern.group("misc.pet.xp-estimator")

    /**
     * REGEX-TEST: Your Squid leveled up to level 19!
     */
    private val petLevelUpPattern by patternGroup.pattern(
        "chat.level-up.clean",
        "Your (?<pet>.+) leveled up to level (?<level>\\d+)!",
    )

    /**
     * REGEX-TEST: Pet Growth: +0.3
     */
    private val beastmasterPetGrowthPattern by patternGroup.pattern(
        "inventory.beastmaster.petgrowth",
        "Pet Growth: \\+(?<amount>[\\d.]+)",
    )

    private val EXP_SHARE = "PET_ITEM_EXP_SHARE".toInternalName()
    private val ALL_SKILLS_BOOST = "PET_ITEM_ALL_SKILLS_BOOST_COMMON".toInternalName()
    private val ALL_SKILLS_SUPER_BOOST = "ALL_SKILLS_SUPER_BOOST".toInternalName()
    private val CRETAN_URN = "CRETAN_URN".toInternalName()
    private val HEPHAESTUS_URN = "HEPHAESTUS_URN".toInternalName()
    private const val BEASTMASTER_CREST_PREFIX = "BEASTMASTER_CREST_"
    private const val BATTLE_EXPERIENCE_ATTRIBUTE = "Battle Experience"
    private const val WHY_NOT_MORE_ATTRIBUTE = "Why Not More"
    private const val ACTIONBAR_SKILL_SOURCE = "actionbar"
    private const val VISIBLE_GAIN_EPSILON = 1.0000001
    private const val UNKNOWN_TOTAL_FRACTION = 0.5
    private const val MAX_TOTAL_FRACTION = 0.999

    private const val MAX_GAIN_QUANTA = 12
    private const val MAX_QUANTA_PARTS = 12
    private val GAIN_QUANTA_MAX_AGE = 10.minutes
    private val SPAWN_AUTOPET_MAX_AGE = 5.seconds
    private val LEVEL_UP_MAX_AGE = 5.seconds
    private val RESYNC_MAX_AGE = 10.minutes
    private val MENU_READ_MAX_AGE = 60.seconds
    private val NON_SKILL_PET_TYPES = setOf("GABAGOOL", "FRACTURED_SOUL")

    private val skillSamples = mutableMapOf<SkillType, SkillProgressSample>()
    private val recentGainQuanta = mutableMapOf<SkillType, MutableMap<Double, SimpleTimeMark>>()
    private val lastEstimateBySkill = mutableMapOf<SkillType, RecentSkillEstimate>()
    private val lastEstimateTimeByPet = mutableMapOf<UUID, SimpleTimeMark>()
    private var beastmasterGrowthCache: Double? = null
    private var pendingLevelUp: PendingPetLevelUp? = null
    private var pendingSpawnAutopetSwap: SpawnAutopetContext? = null

    @HandleEvent(onlyOnSkyblock = true)
    private fun onSkillExpGain(event: SkillExpGainEvent) {
        val currentPet = CurrentPetApi.currentPet
        (val gain, val petUuid) = readSkillGain(event, currentPet?.uuid)
        if (gain <= 0.0) return
        val targetPet = if (petUuid == null) currentPet else getPetByUuid(petUuid)
        targetPet?.gainExpFromSkill(event.skill, gain)
    }

    @HandleEvent(onlyOnSkyblock = true)
    private fun onChat(event: SkyHanniChatEvent.Allow) {
        val cleanMessage = event.message.removeColor().removeResets()
        petLevelUpPattern.matchMatcher(cleanMessage) {
            val currentPet = CurrentPetApi.currentPet ?: return
            if (!group("pet").equals(currentPet.cleanName, ignoreCase = true)) return
            val levelExp = PetUtils.levelToXp(group("level").toInt(), currentPet.fauxInternalName) ?: return

            currentPet.rememberLevelUp(levelExp)
            if (CurrentPetApi.updateCurrentPetExp(levelExp) != null) PetStorageApi.markDirty()
        }
    }

    @HandleEvent(onlyOnSkyblock = true)
    private fun onAccessoryBagUpdate(event: AccessoryBagUpdateEvent) {
        val bagGrowth = event.inventoryItems.values.maxBeastmasterGrowthOrNull() ?: return
        val petStorage = ProfileStorageData.petProfiles?.takeIf { it.beastmasterPetGrowth != bagGrowth } ?: return
        petStorage.beastmasterPetGrowth = bagGrowth
        beastmasterGrowthCache = null
        PetStorageApi.markDirty()
    }

    @HandleEvent(OwnInventoryItemUpdateEvent::class)
    private fun onOwnInventoryItemUpdate() {
        beastmasterGrowthCache = null
    }

    @HandleEvent(ProfileJoinEvent::class)
    private fun onProfileJoin() {
        skillSamples.clear()
        recentGainQuanta.clear()
        beastmasterGrowthCache = null
        resetWorldState()
    }

    @HandleEvent
    private fun onWorldChange() {
        resetWorldState()
    }

    @HandleEvent
    fun onConfigFix(event: ConfigFixEvent) {
        // Todo write config fix that can migrate PetStorageData
    }

    private fun resetWorldState() {
        lastEstimateBySkill.clear()
        lastEstimateTimeByPet.clear()
        pendingLevelUp = null
        pendingSpawnAutopetSwap = null
    }

    fun shouldRecordPetMenuRead(uuid: UUID?): Boolean =
        lastEstimateTimeByPet[uuid]?.let { it.passedSince() <= MENU_READ_MAX_AGE } ?: false

    fun recordAutopetSwap(petData: PetData, previousPet: PetData?, trigger: String?) {
        pendingSpawnAutopetSwap = trigger?.takeIf { it.contains("spawn", ignoreCase = true) }?.let {
            SpawnAutopetContext(petData.uuid, previousPet?.uuid)
        }
    }

    fun resyncFromExactRead(petData: PetData, previousExp: Double?, exactExp: Double?) {
        if (previousExp == null || exactExp == null || exactExp == previousExp) return
        val skill = petData.uuid?.let(::lastEstimatedSkillOrNull) ?: return
        val sample = skillSamples[skill] ?: return
        val petXpPerSkillXp = estimatePetXp(petData, skill, 1.0)?.takeIf { it > 0.0 } ?: return
        val skillDelta = ((exactExp - previousExp) / petXpPerSkillXp).takeIf { abs(it) < 1.0 } ?: return
        skillSamples[skill] = sample.resyncedBy(skillDelta)
    }

    private fun lastEstimatedSkillOrNull(petUuid: UUID): SkillType? =
        lastEstimateBySkill.filterValues { it.petUuid == petUuid && it.createdAt.passedSince() <= RESYNC_MAX_AGE }
            .maxByOrNull { it.value.createdAt }?.key

    private fun readSkillGain(event: SkillExpGainEvent, currentPetUuid: UUID?): SkillGainRead {
        val totalXp = event.totalXp?.takeIf { it > 0.0 }
        return when (event.source) {
            ACTIONBAR_SKILL_SOURCE -> readActionbarGain(event, totalXp, currentPetUuid)
            else -> readChatGain(event, totalXp, currentPetUuid)
        }
    }

    private fun readChatGain(event: SkillExpGainEvent, totalXp: Double?, currentPetUuid: UUID?): SkillGainRead {
        val skill = event.skill
        val expected = skillSamples[skill]?.advancedBy(event.gained, currentPetUuid)
        val sample = listOfNotNull(totalXp, expected?.totalXp).maxOrNull()?.let { inferredTotalXp ->
            expected?.takeIf { abs(inferredTotalXp - it.totalXp) <= VISIBLE_GAIN_EPSILON }?.copy(totalXp = inferredTotalXp)
                ?: SkillProgressSample(inferredTotalXp, inferredTotalXp + UNKNOWN_TOTAL_FRACTION, currentPetUuid)
        }
        if (sample == null) skillSamples.remove(skill) else skillSamples[skill] = sample
        return SkillGainRead(event.gained, currentPetUuid)
    }

    private fun readActionbarGain(event: SkillExpGainEvent, totalXp: Double?, currentPetUuid: UUID?): SkillGainRead {
        val skill = event.skill
        if (event.gained > 0.0) rememberGainQuantum(skill, event.gained)
        if (totalXp == null) {
            skillSamples.remove(skill)
            return SkillGainRead(event.gained, currentPetUuid)
        }

        val previous = skillSamples[skill] ?: event.seedSampleOrNull(totalXp, currentPetUuid)
        if (previous == null || totalXp < previous.totalXp) {
            skillSamples[skill] = SkillProgressSample(totalXp, totalXp + UNKNOWN_TOTAL_FRACTION, currentPetUuid)
            return SkillGainRead(event.gained, currentPetUuid)
        }
        if (totalXp == previous.totalXp) {
            skillSamples[skill] = previous.copy(petUuid = currentPetUuid)
            return SkillGainRead(0.0, currentPetUuid)
        }

        val displayedGain = totalXp - previous.totalXp
        val estimatedGain = event.gained.takeIf { displayedGain.isRoundedVisibleGain(it) }
            ?: decomposeDisplayedGain(skill, displayedGain) ?: displayedGain
        val preciseTotalXp = (previous.preciseTotalXp + estimatedGain).coerceIn(totalXp, totalXp + MAX_TOTAL_FRACTION)
        skillSamples[skill] = SkillProgressSample(totalXp, preciseTotalXp, currentPetUuid)

        val samplePetUuid = previous.petUuid ?: currentPetUuid
        val gainPetUuid = if (consumeSpawnAutopetSwap(skill, samplePetUuid, currentPetUuid)) samplePetUuid else currentPetUuid
        return SkillGainRead(preciseTotalXp - previous.preciseTotalXp, gainPetUuid)
    }

    private fun SkillExpGainEvent.seedSampleOrNull(totalXp: Double, petUuid: UUID?): SkillProgressSample? =
        previousTotalXp?.takeIf { it < totalXp }?.let { SkillProgressSample(it, it, petUuid) }

    private fun Double.isRoundedVisibleGain(visibleGain: Double): Boolean =
        visibleGain > 0.0 && abs(this - visibleGain) <= VISIBLE_GAIN_EPSILON

    private fun consumeSpawnAutopetSwap(skill: SkillType, samplePetUuid: UUID?, currentPetUuid: UUID?): Boolean {
        (val petUuid, val previousPetUuid, val createdAt) = pendingSpawnAutopetSwap ?: return false
        val expired = createdAt.passedSince() > SPAWN_AUTOPET_MAX_AGE
        val swappedPet = samplePetUuid != null && samplePetUuid != currentPetUuid
        val matchesSwap = petUuid == currentPetUuid && (previousPetUuid == null || previousPetUuid == samplePetUuid)
        val consumed = !expired && skill == SkillType.COMBAT && swappedPet && matchesSwap
        if (expired || consumed) pendingSpawnAutopetSwap = null
        return consumed
    }

    private fun rememberGainQuantum(skill: SkillType, gained: Double) {
        val quanta = recentGainQuanta.getOrPut(skill) { mutableMapOf() }
        quanta[gained] = SimpleTimeMark.now()
        if (quanta.size > MAX_GAIN_QUANTA) quanta.minByOrNull { it.value }?.let { quanta.remove(it.key) }
    }

    private fun decomposeDisplayedGain(skill: SkillType, displayedGain: Double): Double? {
        val quantaMap = recentGainQuanta[skill] ?: return null
        quantaMap.values.removeIf { it.passedSince() > GAIN_QUANTA_MAX_AGE }
        val quanta = quantaMap.keys.sortedDescending()
        if (quanta.isEmpty()) return null

        val minQuantum = quanta.last()
        val candidateTenths = mutableSetOf<Long>()

        fun search(startIndex: Int, sum: Double, parts: Int) {
            if (candidateTenths.size > 1) return
            if (sum > displayedGain - 1.0) candidateTenths.add((sum * 10.0).roundToLong())
            if (parts >= MAX_QUANTA_PARTS || sum + minQuantum >= displayedGain + 1.0) return
            for (index in startIndex until quanta.size) {
                val next = sum + quanta[index]
                if (next >= displayedGain + 1.0) continue
                search(index, next, parts + 1)
            }
        }
        search(0, 0.0, 0)

        return candidateTenths.singleOrNull()?.div(10.0)
    }

    private fun PetData.gainExpFromSkill(skill: SkillType, skillGain: Double) {
        val currentExp = exp ?: return
        val petXp = estimatePetXp(this, skill, skillGain) ?: return

        uuid?.let {
            lastEstimateTimeByPet[it] = SimpleTimeMark.now()
            lastEstimateBySkill[skill] = RecentSkillEstimate(it)
        }
        val updated = raiseExpTo(expAfterGain(currentExp, petXp))
        val expShareUpdated = updateExpSharePets(skill, petXp, uuid)
        if (updated || expShareUpdated) PetStorageApi.markDirty()
    }

    private fun PetData.rememberLevelUp(levelExp: Double) {
        val currentExp = exp ?: 0.0
        if (levelExp <= currentExp) return
        val previousExp = pendingLevelUp?.takeIf { it.matches(this) }?.previousExp ?: currentExp
        pendingLevelUp = PendingPetLevelUp(uuid, fauxInternalName, previousExp, levelExp)
    }

    private fun PetData.expAfterGain(currentExp: Double, petXp: Double): Double {
        val pending = pendingLevelUp?.takeIf { it.matches(this) && it.createdAt.passedSince() <= LEVEL_UP_MAX_AGE }
        pendingLevelUp = null
        if (pending == null || currentExp > pending.levelExp) return currentExp + petXp
        return maxOf(pending.previousExp + petXp, pending.levelExp)
    }

    private fun PetData.raiseExpTo(newExp: Double): Boolean {
        if (uuid == CurrentPetApi.currentPet?.uuid) return CurrentPetApi.updateCurrentPetExp(newExp) != null
        if (newExp <= (exp ?: 0.0)) return false
        exp = newExp
        return true
    }

    private fun updateExpSharePets(skill: SkillType, sourcePetXp: Double, sourcePetUuid: UUID?): Boolean {
        val baseRate = expShareBaseRate()
        val whyNotMoreRate = whyNotMoreExpShareRate()
        var updated = false
        PetStorageExpShare.getActivePets().forEach { petData ->
            val currentExp = petData.exp ?: return@forEach
            if (petData.uuid == sourcePetUuid) return@forEach

            val itemRate = if (petData.heldItemInternalName == EXP_SHARE) 0.15 else 0.0
            // Server quirk: Why Not More is extra share rate, not a final multiplier.
            val rate = baseRate + whyNotMoreRate + itemRate
            if (rate <= 0.0) return@forEach

            val petType = PetUtils.getPetType(petData.fauxInternalName) ?: return@forEach
            // EXP Share uses the equipped pet XP, then only the shared pet's base skill type.
            val sharedPetBaseMultiplier = skillBaseMultiplier(petType, skill) ?: return@forEach
            petData.exp = currentExp + sourcePetXp * (rate * sharedPetBaseMultiplier)
            petData.uuid?.let { lastEstimateTimeByPet[it] = SimpleTimeMark.now() }
            updated = true
        }
        return updated
    }

    private fun expShareBaseRate(): Double {
        val dianaRate = if (Perk.SHARING_IS_CARING.isActive) 0.10 else 0.0
        return tamingLevel() * 0.002 + dianaRate
    }

    private fun whyNotMoreExpShareRate(): Double =
        AttributeShardsData.getActiveLevelByAbilityName(WHY_NOT_MORE_ATTRIBUTE) / 100.0

    private fun getPetByUuid(uuid: UUID): PetData? =
        ProfileStorageData.petProfiles?.pets?.firstOrNull { it.uuid == uuid }

    private fun tamingLevel(): Int =
        getSkillInfo(SkillType.TAMING)?.level?.coerceIn(0, SkillType.TAMING.maxLevel) ?: 0

    private fun estimatePetXp(petData: PetData, skill: SkillType, skillXp: Double): Double? {
        val petType = PetUtils.getPetType(petData.fauxInternalName) ?: return null
        val baseMultiplier = skillBaseMultiplier(petType, skill) ?: return null
        val growthMultiplier = 1.0 + petGrowth(petData.heldItemInternalName, skill) / 100.0
        val customMultiplier = PetUtils.getPetXpMultiplier(petData.fauxInternalName)

        return skillXp * baseMultiplier * growthMultiplier * customMultiplier
    }

    private fun skillBaseMultiplier(petType: String, skill: SkillType): Double? = when (skill) {
        SkillType.TAMING,
        SkillType.CARPENTRY,
        -> null

        else -> when {
            petType.replace(" ", "_") in NON_SKILL_PET_TYPES -> null
            petType == "ALL" -> 1.0
            petType == skill.uppercaseName -> matchingSkillMultiplier(skill)
            else -> nonMatchingSkillMultiplier(skill)
        }
    }

    private fun matchingSkillMultiplier(skill: SkillType): Double = when (skill) {
        SkillType.MINING,
        SkillType.FISHING,
        -> 1.5

        else -> 1.0
    }

    private fun nonMatchingSkillMultiplier(skill: SkillType): Double = when (skill) {
        SkillType.MINING,
        SkillType.FISHING,
        -> 0.5

        SkillType.ENCHANTING,
        SkillType.ALCHEMY,
        -> 1.0 / 12.0

        else -> 1.0 / 3.0
    }

    private fun petGrowth(heldItem: NeuInternalName?, skill: SkillType): Double {
        val permanentGrowth = readPetGrowthStatOrNull() ?: modeledPermanentGrowth(heldItem)
        return permanentGrowth + heldItem.skillBoostGrowth(skill) + battleExperienceGrowth(skill)
    }

    private fun readPetGrowthStatOrNull(): Double? =
        SkyblockStat.PET_GROWTH.takeUnless { it.lastAssignment.isFarPast() }?.lastKnownValue

    private fun modeledPermanentGrowth(heldItem: NeuInternalName?): Double {
        val dianaGrowth = if (Perk.PET_XP_BUFF.isActive) 25.0 else 0.0
        return tamingLevel() + dianaGrowth + getBeastmasterGrowth() + heldItem.permanentItemGrowth()
    }

    private fun NeuInternalName?.permanentItemGrowth(): Double = when (this) {
        ALL_SKILLS_BOOST -> 10.0
        ALL_SKILLS_SUPER_BOOST -> 20.0
        CRETAN_URN -> 30.0
        HEPHAESTUS_URN -> 60.0
        else -> 0.0
    }

    private fun NeuInternalName?.skillBoostGrowth(skill: SkillType): Double {
        val rawName = this?.asString() ?: return 0.0
        val prefix = "PET_ITEM_${skill.uppercaseName}_SKILL_BOOST_"
        if (!rawName.startsWith(prefix)) return 0.0
        return when (rawName.removePrefix(prefix)) {
            "COMMON" -> 15.0
            "UNCOMMON" -> 30.0
            "RARE" -> 45.0
            "EPIC" -> 60.0
            "LEGENDARY" -> 75.0
            else -> 0.0
        }
    }

    private fun battleExperienceGrowth(skill: SkillType): Double =
        if (skill == SkillType.COMBAT) AttributeShardsData.getActiveLevelByAbilityName(BATTLE_EXPERIENCE_ATTRIBUTE).toDouble() else 0.0

    private fun getBeastmasterGrowth(): Double =
        beastmasterGrowthCache ?: readBeastmasterGrowth().also { beastmasterGrowthCache = it }

    private fun readBeastmasterGrowth(): Double = maxOf(
        InventoryUtils.getItemsInOwnInventory().maxBeastmasterGrowthOrNull() ?: 0.0,
        ProfileStorageData.petProfiles?.beastmasterPetGrowth ?: 0.0,
    )

    private fun Collection<SafeItemStack>.maxBeastmasterGrowthOrNull(): Double? =
        mapNotNull { it.readBeastmasterGrowthOrNull() }.maxOrNull()

    private fun SafeItemStack.readBeastmasterGrowthOrNull(): Double? {
        if (getInternalNameOrNull()?.asString()?.startsWith(BEASTMASTER_CREST_PREFIX) != true) return null
        return beastmasterPetGrowthPattern.firstMatcher(getCleanLore()) { group("amount").formatDouble() }
    }

    private data class SkillProgressSample(
        val totalXp: Double,
        val preciseTotalXp: Double,
        val petUuid: UUID?,
    ) {
        fun advancedBy(gain: Double, petUuid: UUID?) = SkillProgressSample(totalXp + gain, preciseTotalXp + gain, petUuid)

        fun resyncedBy(skillDelta: Double) =
            copy(preciseTotalXp = (preciseTotalXp + skillDelta).coerceIn(totalXp, totalXp + MAX_TOTAL_FRACTION))
    }

    private data class RecentSkillEstimate(
        val petUuid: UUID,
        val createdAt: SimpleTimeMark = SimpleTimeMark.now(),
    )

    private data class SkillGainRead(
        val gain: Double,
        val petUuid: UUID?,
    )

    private data class PendingPetLevelUp(
        val uuid: UUID?,
        val internalName: NeuInternalName,
        val previousExp: Double,
        val levelExp: Double,
        val createdAt: SimpleTimeMark = SimpleTimeMark.now(),
    ) {
        fun matches(petData: PetData): Boolean =
            uuid?.let { petData.uuid == it } ?: (petData.fauxInternalName == internalName)
    }

    private data class SpawnAutopetContext(
        val petUuid: UUID?,
        val previousPetUuid: UUID?,
        val createdAt: SimpleTimeMark = SimpleTimeMark.now(),
    )
}
