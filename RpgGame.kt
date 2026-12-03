// ============================================================================
//  ПОДЗЕМЕЛЬЕ ХРУСТАЛЬНОГО КОРОЛЯ — пошаговая консольная RPG на Kotlin + Coroutines
//  Всё в одном файле. Нужна библиотека: org.jetbrains.kotlinx:kotlinx-coroutines-core
//
//  Корутины здесь используются для:
//    • runBlocking        — точка входа, весь игровой цикл — suspend-функции
//    • delay              — паузы в бою, чтобы лог читался как «ход за ходом»
//    • withContext(IO)    — блокирующий ввод readln() не вешает корутину
//    • launch + cancel    — анимация «враг думает...» работает параллельно и отменяется
//
//  Где случайность:
//    разброс урона, криты, промахи, порядок хода (инициатива), состав врагов,
//    выбор цели и умения у врагов, дроп предметов, случайные события между боями
//
//  Если консоль показывает «кракозябры» на Windows:  chcp 65001
//  Быстрый режим без пауз (для тестов): переменная окружения RPG_FAST=1
// ============================================================================

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlin.system.exitProcess

const val STAGES = 5                                  // сколько этажей; на последнем — босс
val FAST = System.getenv("RPG_FAST") != null          // режим без пауз

// ============================================================================
//  СПИСОК 1: ПРЕДМЕТЫ
// ============================================================================

enum class ItemType(val consumable: Boolean) {
    WEAPON(false), ARMOR(false), POTION_HP(true), POTION_MP(true), BOMB(true)
}

/** weight — шанс выпадения (чем больше, тем чаще), price — цена в магазине */
data class Item(val name: String, val type: ItemType, val power: Int, val price: Int, val weight: Int)

val ITEMS = listOf(
    // оружие (+ к атаке)
    Item("Ржавый меч", ItemType.WEAPON, 3, 20, 30),
    Item("Стальной меч", ItemType.WEAPON, 6, 60, 18),
    Item("Эльфийский клинок", ItemType.WEAPON, 10, 140, 6),
    Item("Посох ученика", ItemType.WEAPON, 4, 30, 24),
    Item("Рунный жезл", ItemType.WEAPON, 8, 90, 10),
    // броня (+ к защите)
    Item("Кожаная куртка", ItemType.ARMOR, 2, 25, 30),
    Item("Кольчуга", ItemType.ARMOR, 4, 70, 16),
    Item("Латы стража", ItemType.ARMOR, 7, 150, 5),
    // расходники
    Item("Малое зелье лечения", ItemType.POTION_HP, 30, 20, 40),
    Item("Большое зелье лечения", ItemType.POTION_HP, 70, 55, 14),
    Item("Зелье маны", ItemType.POTION_MP, 20, 25, 28),
    Item("Бомба", ItemType.BOMB, 25, 35, 20),
    Item("Огненная бомба", ItemType.BOMB, 45, 70, 8),
)

fun describe(item: Item): String = when (item.type) {
    ItemType.WEAPON -> "+${item.power} к атаке"
    ItemType.ARMOR -> "+${item.power} к защите"
    ItemType.POTION_HP -> "лечит ${item.power} HP"
    ItemType.POTION_MP -> "восстанавливает ${item.power} MP"
    ItemType.BOMB -> "${item.power} урона всем врагам"
}

// ============================================================================
//  СПИСОК 2: МОБЫ (обычные) и СПИСОК 3: БОССЫ
// ============================================================================

/** Особый приём моба: множитель урона, бьёт ли по всем, высасывает ли здоровье */
data class MobMove(val name: String, val mult: Double, val hitsAll: Boolean = false, val drain: Boolean = false)

data class MobTemplate(
    val name: String, val hp: Int, val atk: Int, val def: Int, val spd: Int,
    val tier: Int, val xp: Int, val gold: Int,
    val move: MobMove? = null, val boss: Boolean = false,
)

val MOBS = listOf(
    MobTemplate("Слизень", 22, 5, 0, 3, tier = 1, xp = 8, gold = 5),
    MobTemplate("Крыса-мутант", 20, 6, 0, 8, tier = 1, xp = 8, gold = 4),
    MobTemplate("Гоблин", 28, 7, 1, 6, tier = 1, xp = 10, gold = 8, move = MobMove("Подлый удар", 1.5)),
    MobTemplate("Скелет-лучник", 34, 9, 2, 5, tier = 2, xp = 14, gold = 12, move = MobMove("Меткий выстрел", 1.7)),
    MobTemplate("Вампир-нетопырь", 30, 8, 1, 9, tier = 2, xp = 15, gold = 12, move = MobMove("Укус вампира", 1.0, drain = true)),
    MobTemplate("Орк", 55, 12, 3, 4, tier = 2, xp = 20, gold = 16, move = MobMove("Яростный удар", 1.8)),
    MobTemplate("Тролль", 80, 14, 4, 3, tier = 3, xp = 28, gold = 25, move = MobMove("Топот", 0.8, hitsAll = true)),
    MobTemplate("Призрак", 50, 13, 2, 10, tier = 3, xp = 26, gold = 22, move = MobMove("Леденящий вопль", 0.7, hitsAll = true)),
)

val BOSSES = listOf(
    MobTemplate("Король гоблинов", 140, 15, 5, 6, tier = 9, xp = 60, gold = 80, move = MobMove("Королевский гнев", 1.7), boss = true),
    MobTemplate("Лич Мортис", 120, 17, 4, 8, tier = 9, xp = 70, gold = 90, move = MobMove("Проклятие", 0.9, hitsAll = true), boss = true),
    MobTemplate("Дракон Игнар", 170, 18, 7, 6, tier = 9, xp = 90, gold = 120, move = MobMove("Огненное дыхание", 1.0, hitsAll = true), boss = true),
)

// ============================================================================
//  СПИСОК 4: ГЕРОИ
// ============================================================================

enum class SkillKind { SINGLE, ALL, HEAL }

data class Skill(val name: String, val mpCost: Int, val kind: SkillKind, val mult: Double)

data class HeroTemplate(
    val name: String, val hp: Int, val mp: Int, val atk: Int, val def: Int, val spd: Int, val skill: Skill,
)

val HEROES = listOf(
    HeroTemplate("Рагнар (Воин)", 70, 15, 10, 4, 5, Skill("Мощный удар", 6, SkillKind.SINGLE, 1.9)),
    HeroTemplate("Лиара (Маг)", 42, 40, 9, 1, 7, Skill("Огненный шар", 10, SkillKind.ALL, 1.1)),
    HeroTemplate("Тобиас (Жрец)", 52, 35, 6, 2, 6, Skill("Исцеление", 8, SkillKind.HEAL, 3.0)),
)

// ============================================================================
//  БОЕВАЯ ЕДИНИЦА (и герой, и враг)
// ============================================================================

class Fighter(
    val name: String,
    var maxHp: Int,
    var maxMp: Int,
    var atk: Int,
    var def: Int,
    val spd: Int,
    val isHero: Boolean,
    val skill: Skill? = null,          // умение героя
    val move: MobMove? = null,         // особый приём моба
    val moveChance: Int = 0,           // шанс (в %), что моб применит приём
    val xpReward: Int = 0,
    val goldReward: Int = 0,
) {
    var hp = maxHp
    var mp = maxMp
    var level = 1
    var xp = 0
    var weapon: Item? = null
    var armor: Item? = null
    var defending = false

    val alive get() = hp > 0
    val totalAtk get() = atk + (weapon?.power ?: 0)
    val totalDef get() = def + (armor?.power ?: 0)
}

// ============================================================================
//  УТИЛИТЫ
// ============================================================================

/** Случайный элемент с учётом весов: чем больше weight, тем вероятнее */
fun <T> List<T>.weighted(weight: (T) -> Int): T {
    var roll = Random.nextInt(sumOf { weight(it) })
    for (x in this) {
        roll -= weight(x)
        if (roll < 0) return x
    }
    return last()
}

fun bar(cur: Int, max: Int, width: Int = 10): String {
    var filled = if (max <= 0) 0 else (cur.toDouble() / max * width).toInt().coerceIn(0, width)
    if (cur > 0 && filled == 0) filled = 1
    return "[" + "█".repeat(filled) + "░".repeat(width - filled) + "]"
}

/** Печать строки + пауза (корутинная, не блокирует поток) */
suspend fun say(text: String, pause: Long = 400) {
    println(text)
    if (!FAST) delay(pause)
}

/** Ввод числа из диапазона. Блокирующий readln уходит в Dispatchers.IO */
suspend fun readInt(prompt: String, range: IntRange): Int {
    while (true) {
        print(prompt)
        System.out.flush()
        val line = withContext(Dispatchers.IO) { readlnOrNull() } ?: exitProcess(0)
        val n = line.trim().toIntOrNull()
        if (n != null && n in range) return n
        println("Введите число от ${range.first} до ${range.last}.")
    }
}

/** Анимация «думает...» — отдельная корутина, которую мы отменяем */
suspend fun thinking(who: String) {
    if (FAST) return
    coroutineScope {
        print("$who обдумывает ход")
        val dots = launch {
            while (true) {
                print(".")
                System.out.flush()
                delay(220)
            }
        }
        delay(750)
        dots.cancelAndJoin()
        println()
    }
}

// ============================================================================
//  ИГРА
// ============================================================================

class Game {
    private val party = HEROES.map { t ->
        Fighter(t.name, t.hp, t.mp, t.atk, t.def, t.spd, isHero = true, skill = t.skill)
    }
    private val inventory = mutableListOf<Item>()
    private var gold = 30

    init {
        // стартовый набор берём из общего списка предметов по имени
        listOf("Малое зелье лечения", "Малое зелье лечения", "Зелье маны", "Бомба")
            .forEach { n -> inventory += ITEMS.first { it.name == n } }
    }

    /** true — победа, false — отряд погиб */
    suspend fun run(): Boolean {
        say("\n╔══════════════════════════════════════════╗", 100)
        say("║   ПОДЗЕМЕЛЬЕ ХРУСТАЛЬНОГО КОРОЛЯ         ║", 100)
        say("╚══════════════════════════════════════════╝", 600)

        for (stage in 1..STAGES) {
            say("\n######## ЭТАЖ $stage из $STAGES ########", 700)
            if (stage > 1) randomEvent()

            val enemies = spawnEnemies(stage)
            say("Навстречу выходят: ${enemies.joinToString { it.name }}!", 700)

            if (!battle(enemies)) return false
            reward(enemies)
            if (stage < STAGES) restMenu()
        }
        return true
    }

    // ------------------------------------------------------------------ враги

    private fun spawnEnemies(stage: Int): MutableList<Fighter> {
        val scale = 1.0 + 0.12 * (stage - 1)            // обычные мобы крепнут с этажом
        val templates = mutableListOf<MobTemplate>()
        if (stage == STAGES) {
            templates += BOSSES.random()                // случайный босс из списка боссов
            templates += MOBS.filter { it.tier <= 2 }.random()
        } else {
            val pool = MOBS.filter { it.tier <= 1 + stage / 2 }
            repeat(Random.nextInt(2, 4)) { templates += pool.random() }   // 2–3 моба
        }

        val totals = templates.groupingBy { it.name }.eachCount()
        val seen = mutableMapOf<String, Int>()
        return templates.map { t ->
            val idx = (seen[t.name] ?: 0) + 1
            seen[t.name] = idx
            val label = if ((totals[t.name] ?: 1) > 1) "${t.name} ${'A' + (idx - 1)}" else t.name
            val s = if (t.boss) 1.0 else scale
            Fighter(
                name = label,
                maxHp = (t.hp * s).toInt(), maxMp = 0,
                atk = (t.atk * s).toInt(), def = t.def, spd = t.spd,
                isHero = false,
                move = t.move, moveChance = if (t.boss) 50 else 30,
                xpReward = (t.xp * (1.0 + 0.1 * (stage - 1))).toInt(),
                goldReward = t.gold + Random.nextInt(t.gold / 2 + 1),
            )
        }.toMutableList()
    }

    // ------------------------------------------------------------------- бой

    private suspend fun battle(enemies: List<Fighter>): Boolean {
        var round = 1
        while (party.any { it.alive } && enemies.any { it.alive }) {
            say("\n━━━━━━━━ Раунд $round ━━━━━━━━", 200)
            showField(enemies)

            // инициатива: скорость + случайный бросок (ключ считаем один раз на бойца!)
            val order = (party + enemies).filter { it.alive }
                .map { it to it.spd + Random.nextInt(0, 6) }
                .sortedByDescending { it.second }
                .map { it.first }

            for (f in order) {
                if (!f.alive) continue
                if (party.none { it.alive } || enemies.none { it.alive }) break
                f.defending = false
                if (f.isHero) heroTurn(f, enemies) else enemyTurn(f)
            }
            round++
        }
        return party.any { it.alive }
    }

    private fun showField(enemies: List<Fighter>) {
        println("\n— ВРАГИ —")
        enemies.forEach { e ->
            val state = if (e.alive) "${bar(e.hp, e.maxHp)} ${e.hp}/${e.maxHp}" else "☠"
            println("  ${e.name.padEnd(18)} $state")
        }
        println("— ОТРЯД —")
        party.forEach { h ->
            val state = if (h.alive) "HP ${bar(h.hp, h.maxHp)} ${h.hp}/${h.maxHp}  MP ${h.mp}/${h.maxMp}" else "☠"
            println("  ${h.name.padEnd(18)} $state")
        }
    }

    private suspend fun heroTurn(h: Fighter, enemies: List<Fighter>) {
        val sk = h.skill!!
        while (true) {
            println("\n▶ Ход: ${h.name}   HP ${h.hp}/${h.maxHp}   MP ${h.mp}/${h.maxMp}")
            println("1) Атака   2) ${sk.name} (${sk.mpCost} MP)   3) Предмет   4) Защита")
            when (readInt("> ", 1..4)) {
                1 -> {
                    val target = pickEnemy(enemies) ?: continue
                    strike(h, target, 1.0, "атакует")
                    return
                }
                2 -> {
                    if (h.mp < sk.mpCost) {
                        println("Не хватает маны!")
                        continue
                    }
                    when (sk.kind) {
                        SkillKind.SINGLE -> {
                            val target = pickEnemy(enemies) ?: continue
                            h.mp -= sk.mpCost
                            say("${h.name} применяет «${sk.name}»!", 250)
                            strike(h, target, sk.mult, "бьёт")
                        }
                        SkillKind.ALL -> {
                            h.mp -= sk.mpCost
                            say("${h.name} применяет «${sk.name}»!", 250)
                            enemies.filter { it.alive }.forEach { strike(h, it, sk.mult, "поражает") }
                        }
                        SkillKind.HEAL -> {
                            val target = pickFrom(party.filter { it.alive }, "Кого лечить?") ?: continue
                            h.mp -= sk.mpCost
                            val amount = (h.totalAtk * sk.mult * Random.nextDouble(0.9, 1.2)).toInt()
                            val gain = min(amount, target.maxHp - target.hp)
                            target.hp += gain
                            say("${h.name} применяет «${sk.name}»: ${target.name} +$gain HP")
                        }
                    }
                    return
                }
                3 -> if (useItem(enemies)) return
                4 -> {
                    h.defending = true
                    say("${h.name} встаёт в защиту (урон по нему вдвое меньше до следующего хода).")
                    return
                }
            }
        }
    }

    private suspend fun enemyTurn(e: Fighter) {
        val targets = party.filter { it.alive }
        thinking(e.name)
        // 40% — добивает самого слабого, иначе — случайная цель
        val target = if (Random.nextInt(100) < 40) targets.minByOrNull { it.hp } ?: targets.first() else targets.random()
        val mv = e.move

        if (mv != null && Random.nextInt(100) < e.moveChance) {
            say("${e.name} использует «${mv.name}»!", 250)
            if (mv.hitsAll) {
                targets.forEach { strike(e, it, mv.mult, "задевает") }
            } else {
                val dealt = strike(e, target, mv.mult, "бьёт")
                if (mv.drain && dealt > 0) {
                    val heal = min(dealt / 2, e.maxHp - e.hp)
                    e.hp += heal
                    say("  ${e.name} восстанавливает $heal HP.", 250)
                }
            }
        } else {
            strike(e, target, 1.0, "атакует")
        }
    }

    /** Один удар: промах / крит / разброс урона. Возвращает нанесённый урон */
    private suspend fun strike(att: Fighter, def: Fighter, mult: Double, verb: String): Int {
        if (!def.alive) return 0
        val dodge = min(30, 4 + def.spd)                         // шанс уклониться, %
        if (Random.nextInt(100) < dodge) {
            say("  ${att.name} $verb ${def.name} — ПРОМАХ!", 300)
            return 0
        }
        var raw = att.totalAtk * mult * Random.nextDouble(0.85, 1.15)
        val crit = Random.nextInt(100) < 12
        if (crit) raw *= 1.8
        var dmg = max(1, (raw - def.totalDef * 0.6).toInt())
        if (def.defending) dmg = max(1, dmg / 2)
        def.hp = max(0, def.hp - dmg)
        say("  ${att.name} $verb ${def.name}: -$dmg HP" +
                (if (crit) " (КРИТ!)" else "") + (if (!def.alive) "  ☠ повержен" else ""), 300)
        return dmg
    }

    // ------------------------------------------------------ выбор цели / предмета

    private suspend fun pickEnemy(enemies: List<Fighter>): Fighter? =
        pickFrom(enemies.filter { it.alive }, "Выберите цель:")

    /** Выбор из списка; 0 — отмена (null). Если вариант один — выбирается сам */
    private suspend fun pickFrom(list: List<Fighter>, title: String): Fighter? {
        if (list.size == 1) return list[0]
        println(title)
        list.forEachIndexed { i, f -> println("  ${i + 1}) ${f.name}  HP ${f.hp}/${f.maxHp}") }
        println("  0) Назад")
        val c = readInt("> ", 0..list.size)
        return if (c == 0) null else list[c - 1]
    }

    /** Использовать расходник. enemies == null — вне боя (бомбы недоступны). true — предмет потрачен */
    private suspend fun useItem(enemies: List<Fighter>?): Boolean {
        val stacks = inventory
            .filter { it.type.consumable && (enemies != null || it.type != ItemType.BOMB) }
            .groupBy { it.name }.values.map { it.first() to it.size }
        if (stacks.isEmpty()) {
            println("Нет подходящих предметов.")
            return false
        }
        stacks.forEachIndexed { i, (item, n) -> println("${i + 1}) ${item.name} x$n — ${describe(item)}") }
        println("0) Назад")
        val c = readInt("> ", 0..stacks.size)
        if (c == 0) return false
        val item = stacks[c - 1].first

        when (item.type) {
            ItemType.POTION_HP -> {
                val t = pickFrom(party.filter { it.alive }, "Кого лечить?") ?: return false
                inventory.remove(item)
                val gain = min(item.power, t.maxHp - t.hp)
                t.hp += gain
                say("Использовано «${item.name}»: ${t.name} +$gain HP")
            }
            ItemType.POTION_MP -> {
                val t = pickFrom(party.filter { it.alive }, "Кому восстановить ману?") ?: return false
                inventory.remove(item)
                val gain = min(item.power, t.maxMp - t.mp)
                t.mp += gain
                say("Использовано «${item.name}»: ${t.name} +$gain MP")
            }
            ItemType.BOMB -> {
                inventory.remove(item)
                say("Брошена «${item.name}»! Взрыв задевает всех врагов:", 250)
                enemies!!.filter { it.alive }.forEach { e ->
                    val d = max(1, (item.power * Random.nextDouble(0.85, 1.15)).toInt())
                    e.hp = max(0, e.hp - d)
                    say("  ${e.name}: -$d HP" + if (!e.alive) "  ☠ повержен" else "", 250)
                }
            }
            else -> return false
        }
        return true
    }

    // ----------------------------------------------------- награды и опыт

    private suspend fun reward(enemies: List<Fighter>) {
        val xp = enemies.sumOf { it.xpReward }
        val g = enemies.sumOf { it.goldReward }
        gold += g
        say("\n★ ПОБЕДА! +$xp XP каждому выжившему, +$g золота.", 600)
        party.filter { it.alive }.forEach { gainXp(it, xp) }

        // случайный дроп: у каждого моба 40% шанс уронить предмет (по весам из списка ITEMS)
        enemies.forEach { mob ->
            if (Random.nextInt(100) < 40) {
                val drop = ITEMS.weighted { it.weight }
                inventory += drop
                say("  С ${mob.name} выпало: ${drop.name} (${describe(drop)})", 300)
            }
        }
        // павшие герои приходят в себя, у всех чуть восстанавливается мана
        party.filter { !it.alive }.forEach { h ->
            h.hp = max(1, h.maxHp * 35 / 100)
            say("  ${h.name} приходит в себя (HP ${h.hp}).", 250)
        }
        // небольшой отдых после боя: +15% HP живым, +25% MP всем
        party.forEach { it.hp = min(it.maxHp, it.hp + it.maxHp * 15 / 100) }
        party.forEach { it.mp = min(it.maxMp, it.mp + it.maxMp / 4) }
    }

    private suspend fun gainXp(h: Fighter, amount: Int) {
        h.xp += amount
        while (h.xp >= h.level * 40) {
            h.xp -= h.level * 40
            h.level++
            h.maxHp += 8; h.maxMp += 3; h.atk += 2; h.def += 1
            h.hp = min(h.maxHp, h.hp + h.maxHp / 3)
            say("  ↑ ${h.name} достигает уровня ${h.level}!", 400)
        }
    }

    // ----------------------------------------------------- события между боями

    private suspend fun randomEvent() {
        when (Random.nextInt(100)) {
            in 0..24 -> {
                val item = ITEMS.weighted { it.weight }
                val coins = Random.nextInt(10, 31)
                gold += coins
                inventory += item
                say("Вы нашли сундук! Внутри: ${item.name} и $coins золота.", 800)
            }
            in 25..44 -> {
                val h = party.random()
                val dmg = min(h.hp - 1, max(1, h.maxHp * Random.nextInt(10, 21) / 100))
                h.hp -= dmg
                say("Ловушка! Из стены вылетают шипы — ${h.name} теряет $dmg HP.", 800)
            }
            in 45..64 -> {
                if (Random.nextInt(100) < 75) {
                    party.forEach { it.hp = min(it.maxHp, it.hp + it.maxHp * 3 / 10); it.mp = min(it.maxMp, it.mp + it.maxMp / 5) }
                    say("Целебный источник! Отряд восстанавливает 30% HP и 20% MP.", 800)
                } else {
                    party.forEach { it.hp = max(1, it.hp - it.maxHp / 10) }
                    say("Мутная вода из источника оказалась ядовитой: все теряют по 10% HP.", 800)
                }
            }
            in 65..84 -> shop()
            else -> say("Коридор тих и пуст. Вы идёте дальше.", 600)
        }
    }

    private suspend fun shop() {
        say("Вы встретили бродячего торговца!", 500)
        val stock = List(3) { ITEMS.weighted { it.weight } }.distinctBy { it.name }
        while (true) {
            println("\nЗолото: $gold")
            stock.forEachIndexed { i, item -> println("${i + 1}) ${item.name} — ${item.price} зол.  (${describe(item)})") }
            println("0) Уйти")
            val c = readInt("> ", 0..stock.size)
            if (c == 0) return
            val item = stock[c - 1]
            if (gold >= item.price) {
                gold -= item.price
                inventory += item
                println("Куплено: ${item.name}.")
            } else {
                println("Не хватает золота.")
            }
        }
    }

    // ------------------------------------------------------------- привал

    private suspend fun restMenu() {
        while (true) {
            println("\n— Привал (золото: $gold) —")
            println("1) Статус   2) Экипировка   3) Предметы   4) Идти дальше")
            when (readInt("> ", 1..4)) {
                1 -> status()
                2 -> equipMenu()
                3 -> useItem(null)
                4 -> return
            }
        }
    }

    private fun status() {
        party.forEach { h ->
            println("${h.name.padEnd(16)} ур.${h.level}  HP ${h.hp}/${h.maxHp}  MP ${h.mp}/${h.maxMp}  " +
                    "АТК ${h.totalAtk}  ЗАЩ ${h.totalDef}  [${h.weapon?.name ?: "—"} / ${h.armor?.name ?: "—"}]")
        }
        val bag = inventory.groupBy { it.name }.map { "${it.key} x${it.value.size}" }.joinToString()
        println("Сумка: ${bag.ifEmpty { "пусто" }}")
    }

    private suspend fun equipMenu() {
        while (true) {
            val gear = inventory.filter { it.type == ItemType.WEAPON || it.type == ItemType.ARMOR }
            if (gear.isEmpty()) {
                println("В сумке нет оружия и брони.")
                return
            }
            println("\nЭкипировка в сумке:")
            gear.forEachIndexed { i, g -> println("${i + 1}) ${g.name} (${describe(g)})") }
            println("0) Назад")
            val c = readInt("> ", 0..gear.size)
            if (c == 0) return
            val item = gear[c - 1]
            val hero = pickFrom(party, "Кому надеть?") ?: continue
            val old = if (item.type == ItemType.WEAPON) hero.weapon.also { hero.weapon = item }
                      else hero.armor.also { hero.armor = item }
            inventory.remove(item)
            if (old != null) inventory += old
            println("${hero.name} надевает «${item.name}».")
        }
    }
}

// ============================================================================
//  ТОЧКА ВХОДА
// ============================================================================

fun main() = runBlocking<Unit> {
    System.setOut(PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8"))
    do {
        val won = Game().run()
        if (won) say("\n🏆 Хрустальный король повержен! Подземелье очищено. ПОБЕДА!", 800)
        else say("\n☠ Отряд пал в глубинах подземелья... ПОРАЖЕНИЕ.", 800)
    } while (readInt("\nСыграть ещё раз? 1 — да, 0 — нет: ", 0..1) == 1)
}
