// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.books

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import com.fitbaus.bikebridge.host.R
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.Spinner
import android.widget.SeekBar
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.fitbaus.bikebridge.host.arcade.ExerciseHud
import com.fitbaus.bikebridge.host.youtube.ThumbnailLoader
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal class BooksContent(
    context: Context,
    onRestoreRequested: () -> Unit = {},
    private val onReadingFullscreenChanged: (Boolean) -> Unit = {},
) : LinearLayout(context) {
    val hud = ExerciseHud(context)
    private val store = BooksConnectionStore(context)
    private val preparationAuthorization = PreparationAuthorization { api ->
        api.matches(store.load(), TranscriberConnectionStore(context).load())
    }
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var pending: Future<*>? = null
    private var generation = 0L
    private var active = false
    private var busy = false
    private var connection: BooksConnection? = null
    private var loader: ThumbnailLoader? = null
    private var libraries = emptyList<BooksLibrary>()
    private var selected: BooksLibrary? = null
    private var page = 0
    private var next: Int? = null
    private var searching = false
    private var dialog: AlertDialog? = null
    private val items = ArrayList<BooksItem>()
    private val adapter = BookAdapter()
    private val message = text("", 16f)
    private val setup = ScrollView(context)
    private val protocol = Spinner(context)
    private val address = EditText(context)
    private val port = EditText(context)
    private val subpath = CheckBox(context)
    private val authMethod = RadioGroup(context)
    private val loginChoice = RadioButton(context)
    private val keyChoice = RadioButton(context)
    private val username = EditText(context)
    private val password = EditText(context)
    private val apiKey = EditText(context)
    private val connect = button("CONNECT")
    private val forget = button("FORGET SAVED CONNECTION")
    private val browse = LinearLayout(context)
    private val libraryButton = button("LIBRARY")
    private val searchField = EditText(context)
    private val searchButton = button("SEARCH")
    private val clearSearch = button("CLEAR")
    private val disconnect = button("DISCONNECT")
    private val grid = GridView(context)
    private val previous = button("PREVIOUS")
    private val more = button("NEXT")
    private val pageLabel = text("", 16f)
    private val playerPanel = LinearLayout(context)
    private val prepareButton = playerHeaderAction("Transcription", accented = true)
    private val tvButton = playerHeaderAction("TV", accented = false)
    private val tvDisplay = BooksTvDisplay(context, ::applyTvPlayback, ::beginTvAudio, ::reportTvAudio, ::endTvAudio, ::tvCues) { tvButton.text = it }
    private val playerTitle = text("", 26f)
    private val playerAuthor = text("", 18f)
    private val playerChapter = playerAction("Chapters").apply { gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT }
    private val playerStatus = text("", 18f)
    private val playerTime = text("", 20f)
    private val progressThumb = BooksProgressThumb(resources)
    private val progress = SeekBar(context)
    private val playPause = playerAction("")
    private val rewind = playerAction("-30s")
    private val forward = playerAction("+30s")
    private val rate = playerAction("1×")
    private var playbackIcon = 0
    private var scrubbing = false
    private var playerState = BooksPlayerState()
    private val playback = BooksPlayback(context, ::renderPlayer)
    private var readingFullscreen = false
    private val readAlong = BooksReadAlong(context, onFullscreenRequested = { setReadingFullscreen(!readingFullscreen) },
        playbackPosition = playback::currentPosition, connectionCurrent = store::isCurrent)
    private val narrationBinding = BooksNarrationBinding()

    val floatingPlayer = BooksFloatingPlayer(context, onRestoreRequested, ::stop, playback::toggle) { delta ->
        playback.seek(playerState.positionMs + delta)
    }

    fun minimize(): Boolean {
        if (!active || !BooksFloatingPolicy.canFloat(playerState)) return false
        setReadingFullscreen(false)
        readAlong.dismissBikeSummary()
        dialog?.dismiss()
        dialog = null
        hideKeyboard()
        floatingPlayer.render(playerState, readAlong.floatingNarration(), currentCover())
        readAlong.setPreviewSurfaceActive(false)
        floatingPlayer.show()
        return true
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.BLACK)
        addView(hud, LayoutParams(MATCH, WRAP))
        message.setPadding(dp(12), dp(8), dp(12), dp(8))
        addView(message, LayoutParams(MATCH, WRAP))
        buildSetup()
        buildBrowse()
        buildPlayer()
        setup.visibility = GONE
        browse.visibility = GONE
    }

    fun start() {
        readAlong.setPreviewSurfaceActive(true)
        floatingPlayer.visibility = GONE
        if (active) {
            renderPlayer(playerState)
            return
        }
        active = true
        showSetup("Connecting to Audiobookshelf…")
        request(
            { store.load()?.let { SavedConnection(it, it.api.libraries(), null) } },
            { saved ->
                if (saved == null) showSetup("Connect your Audiobookshelf server.")
                else acceptConnection(saved)
            },
            { showSetup("Saved connection unavailable. Reconnect or forget it. " + failureMessage(it)) },
        )
    }

    fun stop() {
        floatingPlayer.visibility = GONE
        active = false
        playback.stop()
        cancelRequest()
        dialog?.dismiss()
        dialog = null
        hideKeyboard()
        resetConnection()
        address.text.clear()
        port.text.clear()
        apiKey.text.clear()
        username.text.clear()
        password.text.clear()
        searchField.text.clear()
        setup.visibility = GONE
        browse.visibility = GONE
        message.text = ""
    }

    fun trimImageCache() {
        loader?.trimCache()
    }

    fun destroy() {
        stop()
        preparationAuthorization.close()
        playback.destroy()
        tvDisplay.destroy()
        readAlong.destroy()
        worker.shutdownNow()
    }

    private fun buildSetup() {
        setup.isFillViewport = true
        val form = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        form.addView(text("Audiobookshelf", 26f), LayoutParams(MATCH, WRAP))
        form.addView(text("Enter your Audiobookshelf server address and sign in.", 17f), LayoutParams(MATCH, WRAP))
        protocol.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, listOf("https", "http"))
        address.hint = "Host or IP address"
        port.hint = "Port (optional)"
        port.inputType = InputType.TYPE_CLASS_NUMBER
        port.setSingleLine(true)
        port.filters = arrayOf(InputFilter.LengthFilter(5))
        subpath.text = "Use Audiobookshelf subpath"
        address.setSingleLine(true)
        address.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        address.filters = arrayOf(InputFilter.LengthFilter(2048))
        loginChoice.id = View.generateViewId()
        loginChoice.text = "Username / password"
        keyChoice.id = View.generateViewId()
        keyChoice.text = "API key"
        authMethod.orientation = HORIZONTAL
        authMethod.addView(loginChoice)
        authMethod.addView(keyChoice)
        username.hint = "Username"
        username.setSingleLine(true)
        username.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        username.filters = arrayOf(InputFilter.LengthFilter(256))
        password.hint = "Password"
        password.setSingleLine(true)
        password.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        password.filters = arrayOf(InputFilter.LengthFilter(4096))
        password.isSaveEnabled = false
        apiKey.isSaveEnabled = false
        apiKey.hint = "Audiobookshelf API key"
        apiKey.setSingleLine(true)
        apiKey.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        apiKey.filters = arrayOf(InputFilter.LengthFilter(8192))
        val serverRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        serverRow.addView(protocol, LayoutParams(dp(116), dp(56)))
        serverRow.addView(address, LayoutParams(0, dp(56), 1f))
        serverRow.addView(port, LayoutParams(dp(150), dp(56)))
        form.addView(serverRow, LayoutParams(MATCH, WRAP))
        form.addView(subpath, LayoutParams(MATCH, dp(48)))
        form.addView(authMethod, LayoutParams(MATCH, WRAP))
        form.addView(username, LayoutParams(MATCH, dp(56)))
        form.addView(password, LayoutParams(MATCH, dp(56)))
        form.addView(apiKey, LayoutParams(MATCH, dp(56)))
        authMethod.setOnCheckedChangeListener { _, checked ->
            val login = checked == loginChoice.id
            username.visibility = if (login) VISIBLE else GONE
            password.visibility = if (login) VISIBLE else GONE
            apiKey.visibility = if (login) GONE else VISIBLE
            if (login) apiKey.text.clear() else password.text.clear()
        }
        authMethod.check(loginChoice.id)
        connect.setOnClickListener { connect() }
        forget.setOnClickListener { forgetConnection() }
        form.addView(connect, LayoutParams(MATCH, dp(52)))
        form.addView(forget, LayoutParams(MATCH, dp(52)))
        setup.addView(form, FrameLayout.LayoutParams(MATCH, WRAP))
        addView(setup, LayoutParams(MATCH, 0, 1f))
    }

    private fun buildBrowse() {
        browse.orientation = VERTICAL
        val toolbar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        libraryButton.setOnClickListener { chooseLibrary() }
        searchField.hint = "Search book titles"
        searchField.setSingleLine(true)
        searchField.inputType = InputType.TYPE_CLASS_TEXT
        searchField.filters = arrayOf(InputFilter.LengthFilter(200))
        searchField.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        searchField.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                search()
                true
            } else false
        }
        searchButton.setOnClickListener { search() }
        clearSearch.setOnClickListener {
            searchField.text.clear()
            selected?.let { loadPage(it, 0) }
        }
        disconnect.setOnClickListener {
            dialog = AlertDialog.Builder(context)
                .setTitle("Disconnect Audiobookshelf?")
                .setMessage("Forget the saved server and credentials on this bike.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Disconnect") { _, _ -> forgetConnection() }
                .show()
        }
        toolbar.addView(libraryButton, LayoutParams(dp(166), dp(52)))
        toolbar.addView(searchField, LayoutParams(0, dp(52), 1f))
        toolbar.addView(searchButton, LayoutParams(WRAP, dp(52)))
        toolbar.addView(clearSearch, LayoutParams(WRAP, dp(52)))
        toolbar.addView(disconnect, LayoutParams(WRAP, dp(52)))
        browse.addView(toolbar, LayoutParams(MATCH, WRAP))
        grid.numColumns = 5
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.horizontalSpacing = dp(10)
        grid.verticalSpacing = dp(12)
        grid.setPadding(dp(10), dp(8), dp(10), dp(8))
        grid.clipToPadding = false
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ ->
            val current = connection
            val item = items.getOrNull(position)
            if (active && !busy && current != null && item != null) {
                hideKeyboard()
                playback.open(current, item)
            }
        }
        browse.addView(grid, LayoutParams(MATCH, 0, 1f))
        val footer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        previous.setOnClickListener { if (page > 0) selected?.let { loadPage(it, page - 1) } }
        more.setOnClickListener { next?.let { target -> selected?.let { loadPage(it, target) } } }
        pageLabel.gravity = Gravity.CENTER
        footer.addView(previous, LayoutParams(dp(132), dp(48)))
        footer.addView(pageLabel, LayoutParams(0, WRAP, 1f))
        footer.addView(more, LayoutParams(dp(132), dp(48)))
        browse.addView(footer, LayoutParams(MATCH, WRAP))
        addView(browse, LayoutParams(MATCH, 0, 1f))
    }

    private fun buildPlayer() {
        playerPanel.orientation = VERTICAL
        playerPanel.gravity = Gravity.CENTER_HORIZONTAL
        playerPanel.setPadding(dp(20), dp(8), dp(20), dp(8))
        val back = playerHeaderAction("‹  Library", accented = false)
        back.setOnClickListener { playback.stop() }
        back.contentDescription = "Return to library"
        val top = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(back, LayoutParams(WRAP, dp(48)))
        top.addView(View(context), LayoutParams(0, 1, 1f))
        tvButton.setOnClickListener { tvDisplay.choose() }
        top.addView(tvButton, LayoutParams(WRAP, dp(48)))
        prepareButton.setOnClickListener { openPreparation() }
        top.addView(prepareButton, LayoutParams(WRAP, dp(48)))
        playerPanel.addView(top, LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) })
        playerTitle.setTextColor(0xff80baff.toInt())
        playerTitle.gravity = Gravity.CENTER
        playerTitle.maxLines = 2
        playerTitle.ellipsize = TextUtils.TruncateAt.END
        playerPanel.addView(playerTitle, LayoutParams(MATCH, WRAP))
        playerAuthor.setTextColor(0xff80baff.toInt())
        playerAuthor.gravity = Gravity.CENTER
        playerPanel.addView(playerAuthor, LayoutParams(MATCH, WRAP))
        playerPanel.addView(readAlong, LayoutParams(MATCH, 0, 1f))
        playerChapter.setOnClickListener { showChapters() }
        val timeline = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        timeline.addView(playerChapter, LayoutParams(0, dp(44), 1f))
        playerStatus.gravity = Gravity.CENTER
        playerStatus.visibility = GONE
        playerPanel.addView(playerStatus, LayoutParams(MATCH, WRAP))
        playerTime.setTextColor(0xffffe58a.toInt())
        playerTime.gravity = Gravity.CENTER
        timeline.addView(playerTime, LayoutParams(WRAP, WRAP))
        playerPanel.addView(timeline, LayoutParams(MATCH, WRAP))
        progress.max = 10000
        progress.thumb = progressThumb
        progress.thumbOffset = progressThumb.intrinsicWidth / 2
        progress.setPadding(dp(17), progress.paddingTop, dp(17), progress.paddingBottom)
        progress.splitTrack = false
        progress.progressTintList = ColorStateList.valueOf(0xffffce1b.toInt())
        progress.progressBackgroundTintList = ColorStateList.valueOf(0xff3d3d3d.toInt())
        progress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) {
                scrubbing = true
            }

            override fun onProgressChanged(seekBar: SeekBar, value: Int, fromUser: Boolean) {
                progressThumb.updateProgress(value, seekBar.max)
                if (fromUser) playerState.session?.let {
                    playerTime.text = clock(it.durationMs * value / 10000) + " / " + clock(it.durationMs)
                }
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                scrubbing = false
                playerState.session?.let { playback.seek(it.durationMs * seekBar.progress / 10000) }
            }
        })
        playerPanel.addView(progress, LayoutParams(MATCH, dp(40)))
        val controls = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        rewind.setCompoundDrawablesWithIntrinsicBounds(R.drawable.books_rotate_ccw, 0, 0, 0)
        forward.setCompoundDrawablesWithIntrinsicBounds(R.drawable.books_rotate_cw, 0, 0, 0)
        rewind.contentDescription = "Skip back 30 seconds"
        forward.contentDescription = "Skip forward 30 seconds"
        rewind.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
        forward.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
        rewind.setOnClickListener { playback.seek(playerState.positionMs - 30_000) }
        forward.setOnClickListener { playback.seek(playerState.positionMs + 30_000) }
        playPause.setOnClickListener {
            if (playerState.failed) {
                val current = connection
                val item = playerState.item
                if (current != null && item != null) playback.open(current, item)
            } else playback.toggle()
        }
        rate.setOnClickListener {
            val speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
            dialog = AlertDialog.Builder(context).setTitle("Playback speed")
                .setItems(speeds.map { "${it}×" }.toTypedArray()) { _, index -> playback.speed(speeds[index]) }
                .show()
        }
        for (control in listOf(rewind, playPause, forward, rate)) {
            controls.addView(control, LayoutParams(WRAP, dp(48)).apply { leftMargin = dp(8); rightMargin = dp(8) })
        }
        playerPanel.addView(controls, LayoutParams(MATCH, WRAP))
        playerPanel.visibility = GONE
        addView(playerPanel, LayoutParams(MATCH, 0, 1f))
    }

    fun leaveFullscreen() = setReadingFullscreen(false)

    fun exitReadingFullscreen(): Boolean {
        if (!readingFullscreen) return false
        setReadingFullscreen(false)
        return true
    }

    private fun setReadingFullscreen(fullscreen: Boolean) {
        if (readingFullscreen == fullscreen) return
        if (fullscreen && (!active || !readAlong.canEnterFullscreen())) return
        readingFullscreen = fullscreen
        hud.visibility = VISIBLE
        playerPanel.visibility = if (active && playerState.item != null) VISIBLE else GONE
        val chrome = if (fullscreen) GONE else VISIBLE
        message.visibility = chrome
        for (index in 0 until playerPanel.childCount) {
            val child = playerPanel.getChildAt(index)
            if (child !== readAlong) child.visibility = if (child === playerStatus) {
                if (!fullscreen && playerStatus.text.isNotEmpty()) VISIBLE else GONE
            } else chrome
        }
        playerPanel.setPadding(if (fullscreen) 0 else dp(20), if (fullscreen) 0 else dp(8),
            if (fullscreen) 0 else dp(20), if (fullscreen) 0 else dp(8))
        readAlong.setFullscreen(fullscreen)
        onReadingFullscreenChanged(fullscreen)
    }

    private fun currentCover() = (readAlong.cover.drawable as? BitmapDrawable)?.bitmap

    private fun tvCues(session: BooksPlaybackSession, revision: String, startMs: Long, endMs: Long): List<BooksCue> =
        readAlong.tvCues(session, revision, startMs, endMs)

    private fun beginTvAudio(session: BooksPlaybackSession): Boolean {
        if (!active || playerState.session !== session || playerState.failed) return false
        val current = connection ?: return false
        if (!store.isCurrent(current)) return false
        return playback.beginTvAudio(session)
    }

    private fun reportTvAudio(session: BooksPlaybackSession, report: BooksTvAudioReport, stopping: Boolean) {
        if (!active || playerState.session !== session || playerState.failed) return
        val current = connection ?: return
        if (!store.isCurrent(current)) return
        playback.reportTvAudio(session, report, stopping)
    }

    private fun endTvAudio(session: BooksPlaybackSession, confirmed: Boolean) {
        playback.endTvAudio(session, confirmed && active && connection?.let(store::isCurrent) == true)
    }

    private fun applyTvPlayback(session: BooksPlaybackSession, playing: Boolean) {
        if (!active || playerState.session !== session || playerState.failed) return
        val current = connection ?: return
        if (!store.isCurrent(current)) return
        playback.setRemotePlaying(session, playing)
    }

    private fun renderPlayer(state: BooksPlayerState) {
        playerState = state
        val show = active && state.item != null
        if (!show || state.failed) setReadingFullscreen(false)
        if (!show && narrationBinding.clear()) {
            readAlong.close()
            loader?.clear(readAlong.cover)
        }
        playerPanel.visibility = if (show) VISIBLE else GONE
        if (!show) {
            tvDisplay.stop()
            floatingPlayer.visibility = GONE
            floatingPlayer.clearCover()
            if (active && connection != null) browse.visibility = VISIBLE
            scrubbing = false
            return
        }
        browse.visibility = GONE
        setup.visibility = GONE
        prepareButton.isEnabled = state.session != null && !state.failed
        val current = connection
        val item = state.item
        val narrationAvailable = if (current != null) {
            narrationBinding.render(current.address, item.id,
                open = { key ->
                    setReadingFullscreen(false)
                    readAlong.open(key, state, current)
                    loader?.bind(readAlong.cover, item.id)
                },
                update = { readAlong.render(state) },
                unavailable = { error ->
                    android.util.Log.w("BooksContent", "Narration disabled: " + error.javaClass.simpleName)
                    setReadingFullscreen(false)
                    readAlong.close()
                    loader?.clear(readAlong.cover)
                })
        } else {
            if (narrationBinding.clear()) {
                setReadingFullscreen(false)
                readAlong.close()
                loader?.clear(readAlong.cover)
            }
            false
        }
        if (floatingPlayer.visibility == VISIBLE) floatingPlayer.render(state, readAlong.floatingNarration(), currentCover())
        playerTitle.text = state.item?.title.orEmpty()
        playerAuthor.text = state.item?.author.orEmpty()
        val playbackStatus = BooksPlayerPresentation.status(state.status)
        val status = if (!narrationAvailable && !state.failed) {
            listOf(playbackStatus, "Narration unavailable · audio continues").filter { it.isNotEmpty() }.joinToString(" · ")
        } else playbackStatus
        playerStatus.text = status
        playerStatus.visibility = if (!readingFullscreen && status.isNotEmpty()) VISIBLE else GONE
        val session = state.session
        val chapter = session?.let { it.chapters.getOrNull(it.chapterAt(state.positionMs)) }
        playerChapter.text = chapter?.let { "Chapters · " + it.title } ?: "Chapters"
        playerChapter.visibility = if (session?.chapters?.isNotEmpty() == true) VISIBLE else INVISIBLE
        playerChapter.maxLines = 1
        playerChapter.ellipsize = TextUtils.TruncateAt.END
        playerChapter.isEnabled = session?.chapters?.isNotEmpty() == true && !state.failed
        val ready = session != null && !state.failed
        tvButton.isEnabled = ready
        val displayFrame = if (session != null && !state.failed && current != null && store.isCurrent(current)) {
            val position = state.positionMs.coerceIn(0L, session.durationMs)
            BooksTvFrame(item.title, item.author, clock(position) + " / " + clock(session.durationMs),
                if (narrationAvailable) readAlong.floatingNarration().orEmpty() else "",
                if (narrationAvailable) readAlong.tvSummary() else "",
                if (state.playing) "PLAYING" else if (state.wantsPlay) "BUFFERING" else "PAUSED",
                if (session.durationMs > 0) (position * 1000 / session.durationMs).toInt() else 0)
        } else null
        tvDisplay.update(session.takeIf { displayFrame != null }, displayFrame, current, item.id,
            state.tvAudioIntent, state.speed)
        progress.isEnabled = ready
        rewind.isEnabled = ready
        forward.isEnabled = ready
        rate.isEnabled = ready && state.tvAudioIntent == null
        playPause.isEnabled = ready || state.failed
        val icon = if (state.failed) 0 else if (state.wantsPlay) R.drawable.books_pause else R.drawable.books_play
        if (playbackIcon != icon) {
            playbackIcon = icon
            playPause.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
        }
        playPause.text = if (state.failed) "Retry" else ""
        playPause.contentDescription = if (state.failed) "Retry playback" else if (state.wantsPlay) "Pause" else "Play"
        rate.text = "${state.speed}×"
        if (!scrubbing) {
            playerTime.text = clock(state.positionMs) + " / " + clock(session?.durationMs ?: 0)
            progress.progress = if (session != null && session.durationMs > 0)
                (state.positionMs * 10000 / session.durationMs).toInt().coerceIn(0, 10000) else 0
        }
    }

    private fun openPreparation() {
        val current = connection ?: return
        val item = playerState.item ?: return
        val session = playerState.session ?: return
        if (playerState.failed) return
        dialog?.dismiss()
        dialog = TranscriberManagementDialog(context, null, current, item, session,
            preparationAuthorization::track).show()
    }

    private fun showChapters() {
        val chapters = playerState.session?.chapters ?: return
        dialog = AlertDialog.Builder(context).setTitle("Chapters")
            .setItems(chapters.map { it.title + "  ·  " + clock(it.startMs) }.toTypedArray()) { _, index ->
                playback.seek(chapters[index].startMs)
            }.show()
    }

    private fun clock(ms: Long): String {
        val seconds = ms.coerceAtLeast(0) / 1000
        return java.lang.String.format(java.util.Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    private fun connect() {
        if (!active || busy) return
        val serverAddress = try {
            BooksServer.address(protocol.selectedItem.toString(), address.text.toString(), port.text.toString(), subpath.isChecked)
        } catch (_: Exception) {
            message.text = "Check host, port and protocol. HTTP requires a private IPv4 address."
            return
        }
        val server = BooksServer(serverAddress)
        val login = authMethod.checkedRadioButtonId == loginChoice.id
        val user = username.text.toString().trim()
        val secret = if (login) password.text.toString() else apiKey.text.toString().trim()
        if (login && user.isBlank()) {
            message.text = "Enter your Audiobookshelf username."
            return
        }
        if (!login && secret.isBlank()) {
            message.text = "Enter your Audiobookshelf API key."
            return
        }
        hideKeyboard()
        password.text.clear()
        message.text = "Checking connection…"
        request(
            {
                val credentials = if (login) BooksAuth(server).login(user, secret) else BooksCredentials(secret)
                val candidate = BooksConnection(serverAddress, credentials)
                SavedConnection(candidate, candidate.api.libraries(), store.prepare(candidate))
            },
            { saved ->
                try {
                    saved.envelope?.let { store.save(saved.connection, it) }
                    apiKey.text.clear()
                    acceptConnection(saved)
                } catch (_: Exception) {
                    message.text = "Could not securely save this connection."
                }
            },
            { message.text = failureMessage(it) },
        )
    }

    private fun acceptConnection(saved: SavedConnection) {
        resetConnection()
        connection = saved.connection
        loader = ThumbnailLoader(dp(160), fetchBitmap = BooksCoverFetcher(saved.connection)::fetch)
        libraries = saved.libraries
        setup.visibility = GONE
        browse.visibility = VISIBLE
        val first = libraries.firstOrNull()
        if (first == null) {
            message.text = "No audiobook libraries are available to this account."
            updateControls()
        } else {
            loadPage(first, 0)
        }
    }

    private fun chooseLibrary() {
        if (busy || libraries.isEmpty()) return
        dialog = AlertDialog.Builder(context)
            .setTitle("Audiobook library")
            .setItems(libraries.map { it.name }.toTypedArray()) { _, which ->
                searchField.text.clear()
                loadPage(libraries[which], 0)
            }
            .show()
    }

    private fun loadPage(library: BooksLibrary, target: Int) {
        val current = connection ?: return
        selected = library
        searching = false
        page = target
        next = null
        replaceItems(emptyList())
        message.text = "Loading " + library.name + "…"
        request(
            { current.api.items(library.id, target) },
            { result ->
                next = result.nextPage
                replaceItems(result.items)
                message.text = if (items.isEmpty()) "No audiobooks on this page." else library.name
            },
            { message.text = failureMessage(it) + " Select the library to retry." },
        )
    }

    private fun search() {
        if (!active || busy) return
        val library = selected ?: return
        val current = connection ?: return
        val query = searchField.text.toString().trim()
        if (query.isEmpty()) {
            loadPage(library, 0)
            return
        }
        hideKeyboard()
        searching = true
        next = null
        replaceItems(emptyList())
        message.text = "Searching…"
        request(
            { current.api.search(library.id, query) },
            { result ->
                replaceItems(result)
                message.text = if (items.isEmpty()) "No matching book titles." else "Search results (up to 20)"
            },
            { message.text = failureMessage(it) },
        )
    }

    private fun forgetConnection() {
        cancelRequest()
        try {
            store.clear()
            preparationAuthorization.clear()
            resetConnection()
            address.text.clear()
            port.text.clear()
            subpath.isChecked = false
            protocol.setSelection(0)
            apiKey.text.clear()
            username.text.clear()
            password.text.clear()
            searchField.text.clear()
            showSetup("Audiobookshelf disconnected.")
        } catch (_: Exception) {
            message.text = "Could not forget the saved connection."
        }
        updateControls()
    }

    private fun resetConnection() {
        tvDisplay.stop()
        setReadingFullscreen(false)
        floatingPlayer.clearCover()
        readAlong.close()
        loader?.clear(readAlong.cover)
        narrationBinding.clear()
        loader?.shutdown()
        loader = null
        connection = null
        libraries = emptyList()
        selected = null
        page = 0
        next = null
        searching = false
        grid.adapter = null
        items.clear()
        grid.adapter = adapter
    }

    private fun showSetup(status: String) {
        setup.visibility = VISIBLE
        browse.visibility = GONE
        message.text = status
        updateControls()
    }

    private fun replaceItems(result: List<BooksItem>) {
        loader?.pause()
        items.clear()
        items.addAll(result)
        adapter.notifyDataSetChanged()
        grid.setSelection(0)
    }

    private fun cancelRequest() {
        generation += 1
        pending?.cancel(true)
        pending = null
        busy = false
    }

    private fun <T> request(action: () -> T, success: (T) -> Unit, failure: (Exception) -> Unit) {
        if (!active) return
        cancelRequest()
        val ticket = generation
        busy = true
        updateControls()
        pending = worker.submit {
            val result = try {
                Result.success(action())
            } catch (error: Exception) {
                Result.failure(error)
            }
            main.post {
                if (active && ticket == generation) {
                    pending = null
                    busy = false
                    result.fold(success, { error -> failure(error as? Exception ?: IllegalStateException()) })
                    updateControls()
                }
            }
        }
    }

    private fun updateControls() {
        connect.isEnabled = !busy
        address.isEnabled = !busy
        protocol.isEnabled = !busy
        port.isEnabled = !busy
        subpath.isEnabled = !busy
        apiKey.isEnabled = !busy
        username.isEnabled = !busy
        password.isEnabled = !busy
        loginChoice.isEnabled = !busy
        keyChoice.isEnabled = !busy
        forget.isEnabled = !busy
        libraryButton.isEnabled = !busy && libraries.isNotEmpty()
        libraryButton.text = selected?.name ?: "LIBRARY"
        libraryButton.maxLines = 1
        libraryButton.ellipsize = TextUtils.TruncateAt.END
        searchField.isEnabled = !busy && selected != null
        searchButton.isEnabled = searchField.isEnabled
        clearSearch.isEnabled = !busy && selected != null
        disconnect.isEnabled = true
        previous.isEnabled = !busy && !searching && page > 0
        more.isEnabled = !busy && !searching && next != null
        pageLabel.text = if (searching) "Search" else if (selected != null) "Page " + (page + 1) else ""
    }

    private fun hideKeyboard() {
        val manager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        manager?.hideSoftInputFromWindow(windowToken, 0)
        address.clearFocus()
        port.clearFocus()
        apiKey.clearFocus()
        username.clearFocus()
        password.clearFocus()
        searchField.clearFocus()
    }

    private fun failureMessage(error: Exception): String = when (error) {
        is BooksHttpFailure -> when (error.status) {
            401, 403 -> "Sign-in rejected or session expired. Check your credentials or reconnect."
            else -> "Audiobookshelf returned HTTP " + error.status + "."
        }
        else -> "Could not contact Audiobookshelf or read its response."
    }

    private fun playerAction(label: String) = Button(context).apply {
        text = label
        setAllCaps(false)
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.TRANSPARENT)
        stateListAnimator = null
        elevation = 0f
        textSize = 18f
        minWidth = dp(48)
        minimumWidth = dp(48)
        setPadding(dp(8), 0, dp(8), 0)
        compoundDrawablePadding = dp(6)
    }

    private fun playerHeaderAction(label: String, accented: Boolean) = Button(context).apply {
        text = label
        setAllCaps(false)
        textSize = 17f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        minWidth = dp(116)
        minimumWidth = dp(116)
        setPadding(dp(18), 0, dp(18), 0)
        stateListAnimator = null
        elevation = 0f
        backgroundTintList = null
        val disabled = intArrayOf(-android.R.attr.state_enabled)
        val normal = intArrayOf()
        val accent = 0xffffce1b.toInt()
        val fill = if (accented) 0xff121212.toInt() else 0xff20252d.toInt()
        val stroke = if (accented) accent else 0xff404751.toInt()
        fun shape(color: Int, border: Int) = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(color)
            setStroke(dp(1), border)
        }
        val states = StateListDrawable().apply {
            addState(disabled, shape(0xff171b20.toInt(), 0xff343a42.toInt()))
            addState(normal, shape(fill, stroke))
        }
        background = RippleDrawable(ColorStateList.valueOf(if (accented) 0x33ffce1b else 0x33ffffff), states, null)
        setTextColor(ColorStateList(arrayOf(disabled, normal),
            intArrayOf(0xff777e87.toInt(), if (accented) accent else Color.WHITE)))
    }

    private fun button(label: String) = Button(context).apply { text = label }

    private fun text(label: String, size: Float) = TextView(context).apply {
        text = label
        textSize = size
        setTextColor(Color.WHITE)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private data class SavedConnection(val connection: BooksConnection, val libraries: List<BooksLibrary>, val envelope: String?)

    private inner class BookAdapter : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): BooksItem = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val card = convertView as? BookCard ?: BookCard()
            val item = getItem(position)
            card.title.text = item.title
            card.author.text = item.author
            card.contentDescription = item.title + ", " + item.author
            loader?.bind(card.cover, item.id)
            return card
        }
    }

    private inner class BookCard : LinearLayout(context) {
        val cover = ImageView(context)
        val title = text("", 16f)
        val author = text("", 13f)

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            cover.scaleType = ImageView.ScaleType.FIT_CENTER
            cover.setBackgroundColor(Color.rgb(30, 30, 30))
            addView(cover, LayoutParams(MATCH, dp(128)))
            title.maxLines = 2
            title.ellipsize = TextUtils.TruncateAt.END
            title.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            addView(title, LayoutParams(MATCH, dp(44)))
            author.setTextColor(Color.LTGRAY)
            author.maxLines = 1
            author.ellipsize = TextUtils.TruncateAt.END
            author.gravity = Gravity.CENTER
            addView(author, LayoutParams(MATCH, dp(24)))
        }
    }

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
