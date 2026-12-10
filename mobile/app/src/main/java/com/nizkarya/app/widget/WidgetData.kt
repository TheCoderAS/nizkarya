package com.nizkarya.app.widget

import android.os.SystemClock
import com.google.firebase.auth.FirebaseAuth
import com.nizkarya.app.data.HabitRepo
import com.nizkarya.app.data.TodoRepo
import com.nizkarya.app.logic.HabitLogic
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** One line on a widget: a task or a habit, already reduced to what draws. */
data class WidgetRow(
    val id: String,
    val isHabit: Boolean,
    val title: String,
    val time: String?,
    val done: Boolean,
    val late: Boolean
)

/**
 * Everything the widgets draw, resolved once per update.
 *
 * A widget cannot hold a Firestore listener, so it reads on each update
 * instead. Those reads come off the local cache first and only fall back to
 * the server when there is nothing on disk yet, because a home screen has no
 * patience for a round trip and the cache already carries every write made on
 * this phone.
 */
data class WidgetSnapshot(
    val signedIn: Boolean,
    val dateLabel: String,
    val done: Int,
    val total: Int,
    val rows: List<WidgetRow>,
    val habits: List<WidgetRow>
) {
    val allDone: Boolean get() = total > 0 && done == total

    companion object {
        val SignedOut = WidgetSnapshot(false, "", 0, 0, emptyList(), emptyList())
    }
}

object WidgetData {

    /**
     * How long one answer is worth reusing.
     *
     * A refresh redraws every widget on the home screen and each one asks for
     * the data separately, so a phone with all three placed used to do six
     * whole-collection reads for a single tick. They all want the same answer
     * within the same few milliseconds, so the first one pays and the rest
     * read it off this. Anything that changes the data calls [invalidate], so
     * this window can never hold a stale tick in front of you.
     */
    private const val REUSE_WINDOW_MS = 4_000L

    /**
     * How long a redraw will wait on the server before drawing what it has.
     *
     * Only the system's own update takes this path. Even when it runs out, the
     * reads carry on in the background and land in the cache, so the next draw
     * has them.
     */
    private const val SERVER_READ_MS = 2_500L

    private val dateLabel = DateTimeFormatter.ofPattern("EEE, d MMM")
    private val clock = DateTimeFormatter.ofPattern("HH:mm")

    private val lock = Mutex()
    private var held: WidgetSnapshot? = null
    private var heldAt = 0L

    @Volatile private var wantServerRead = false

    /** Throw the held answer away, because something just moved the data. */
    fun invalidate() {
        held = null
        // A local change wants to be on screen now, so it does not inherit a
        // pending request to go and ask the server first.
        wantServerRead = false
    }

    /**
     * Ask the next load to go to the server rather than the disk.
     *
     * Reading the cache is what makes a tap on a widget instant, but it also
     * means a change made on another device has no way in: with the app shut
     * there is no listener, and the cache cannot know what it has not been
     * told. The system's periodic update is not on anyone's critical path, so
     * that one spends a round trip and brings the rest of the world with it.
     */
    fun requestServerRead() {
        invalidate()
        wantServerRead = true
    }

    /**
     * Everything a widget draws, and never an exception.
     *
     * provideGlance throwing is not a quiet failure: Glance catches it and
     * replaces the whole widget with its own error card. Signed out is a state
     * worth drawing, a crash is not, so every way this can fail ends at the
     * same place.
     */
    suspend fun load(): WidgetSnapshot =
        runCatching { resolve() }.getOrElse { WidgetSnapshot.SignedOut }

    private suspend fun resolve(): WidgetSnapshot = lock.withLock {
        val now = SystemClock.elapsedRealtime()
        val reusable = held
        if (reusable != null && now - heldAt < REUSE_WINDOW_MS) return@withLock reusable
        val fresh = read()
        held = fresh
        heldAt = now
        fresh
    }

    private suspend fun read(): WidgetSnapshot {
        // Firebase is reached through getInstance rather than held, and that
        // call throws outright when the default app has not been initialised.
        // It sat outside the catch below, so a widget drawn in a process where
        // Firebase was not up yet took the whole composition down with it.
        val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
            ?: return WidgetSnapshot.SignedOut
        return runCatching { build(uid) }.getOrElse { WidgetSnapshot.SignedOut }
    }

    private suspend fun build(uid: String): WidgetSnapshot {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val now = LocalTime.now(zone)

        // Off the disk by default, because a widget redraw that waits on the
        // radio is a widget redraw that does not happen. One caller asks for
        // the server instead, under a shared ceiling so that a bad connection
        // costs one wait rather than two.
        val fromServer = wantServerRead
        wantServerRead = false
        val remote = if (fromServer) {
            withTimeoutOrNull(SERVER_READ_MS) {
                TodoRepo.fetchAll(uid) to HabitRepo.fetchAll(uid)
            }
        } else {
            null
        }
        val todos = (remote?.first ?: TodoRepo.fetchAllLocal(uid))
            .filter { it.archivedAt == null }
        val habits = (remote?.second ?: HabitRepo.fetchAllLocal(uid))
            .filter { it.archivedAt == null }

        val todayTodos = todos.filter { todo ->
            val at = todo.scheduledDate?.toDate()?.toInstant()?.atZone(zone)?.toLocalDate()
            at == today
        }
        val todayHabits = habits.filter { HabitLogic.isScheduledToday(it) }

        val taskRows = todayTodos.map { todo ->
            val at = todo.scheduledDate?.toDate()?.toInstant()?.atZone(zone)?.toLocalTime()
            val complete = todo.status == "completed"
            WidgetRow(
                id = todo.id,
                isHabit = false,
                title = todo.title,
                time = at?.format(clock),
                done = complete,
                late = !complete && at != null && at < now
            )
        }
        val habitRows = todayHabits.map { habit ->
            val at = habit.reminderTime.takeIf { it.isNotBlank() }
                ?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
            WidgetRow(
                id = habit.id,
                isHabit = true,
                title = habit.title,
                time = at?.format(clock),
                done = HabitLogic.isDoneToday(habit),
                late = false
            )
        }

        // Unfinished first and in time order, because a widget is a short list
        // and the next thing to do has to be in it. Finished work keeps its
        // place in the count but sinks to the bottom.
        val rows = (taskRows + habitRows).sortedWith(
            compareBy<WidgetRow> { it.done }
                .thenBy { it.time ?: "99:99" }
                .thenBy { it.title.lowercase() }
        )

        return WidgetSnapshot(
            signedIn = true,
            dateLabel = today.format(dateLabel),
            done = rows.count { it.done },
            total = rows.size,
            rows = rows,
            habits = habitRows.sortedWith(
                compareBy<WidgetRow> { it.done }.thenBy { it.time ?: "99:99" }
            )
        )
    }
}
