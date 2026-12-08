package ru.student.drivenext.presentation

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SearchView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import ru.student.drivenext.R
import ru.student.drivenext.domain.Account
import ru.student.drivenext.domain.Car

class DashboardScreen(
    private val activity: MainActivity,
    private val model: DashboardViewModel,
    private val pickAvatar: () -> Unit,
    private val logout: () -> Unit
) {
    private val prefs = activity.getSharedPreferences("drivenext_display", 0)
    private var dark = prefs.getBoolean("dark", false)
    private val ink get() = if (dark) 0xFFF9F5FF.toInt() else 0xFF23143F.toInt()
    private val muted get() = if (dark) 0xFFD4C8EB.toInt() else 0xFF625972.toInt()
    private val background get() = if (dark) 0xFF1E162D.toInt() else 0xFFFFFFFF.toInt()
    private val surface get() = if (dark) 0xFF302341.toInt() else 0xFFF4F0FF.toInt()
    private val accent get() = if (dark) 0xFFD1BBFF.toInt() else 0xFF5836BE.toInt()

    private val root = column()
    private val content = column()
    private var renderedPage: DashboardPage? = null
    private var heading: TextView? = null
    private var searchBack: View? = null
    private var search: SearchView? = null
    private var syncingQuery = false
    private var status: LinearLayout? = null
    private var accountBlock: LinearLayout? = null
    private var renderedAccount: Triple<Account?, Boolean, String?>? = null
    private var catalogStatus: Triple<Boolean, String?, Boolean>? = null
    private var adapter: CarAdapter? = null

    init {
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(navigation(), LinearLayout.LayoutParams(-1, dp(64)))
    }

    fun view(): View = root

    fun render(state: DashboardState) {
        if (renderedPage != state.page) {
            renderedPage = state.page
            renderedAccount = null
            catalogStatus = null
            heading = null
            search = null
            searchBack = null
            status = null
            accountBlock = null
            adapter = null
            content.removeAllViews()
            root.setBackgroundColor(background)
            root.removeViewAt(1)
            root.addView(navigation(), LinearLayout.LayoutParams(-1, dp(64)))
            when (state.page) {
                DashboardPage.CATALOG -> catalog(state)
                DashboardPage.SETTINGS -> settings()
                DashboardPage.PROFILE -> profile()
                DashboardPage.DETAILS, DashboardPage.RENTAL -> carPage(state)
                DashboardPage.BOOKINGS -> {
                    val section = scrollSection("Мои бронирования")
                    section.addView(label("У вас пока нет бронирований.", 16, muted))
                    section.addView(button("К автомобилям") { model.show(DashboardPage.CATALOG) })
                }
                DashboardPage.ADD_CAR -> scrollSection("Подключить свой автомобиль")
                    .addView(label("Добавление автомобиля будет доступно после подключения сервиса для владельцев.", 16, muted))
            }
        }
        if (state.page == DashboardPage.CATALOG) {
            heading?.text = if (state.query.isBlank()) "Главная" else "Результаты поиска"
            searchBack?.visibility = if (state.query.isBlank()) View.GONE else View.VISIBLE
            search?.let { field ->
                if (field.query.toString() != state.query) {
                    syncingQuery = true
                    field.setQuery(state.query, false)
                    syncingQuery = false
                }
            }
            adapter?.submitList(state.cars)
            val snapshot = Triple(state.loadingCars, state.carError, state.cars.isEmpty())
            if (catalogStatus != snapshot) {
                catalogStatus = snapshot
                status?.apply {
                    removeAllViews()
                    when {
                        state.loadingCars -> addView(progress())
                        state.carError != null -> {
                            addView(label(state.carError, 16, muted))
                            addView(button("Повторить") { model.retryCatalog() })
                        }
                        state.cars.isEmpty() -> addView(label(
                            if (state.query.isBlank()) "Сейчас нет доступных автомобилей."
                            else "По этому запросу ничего не найдено.", 16, muted))
                    }
                }
            }
        }
        val accountSnapshot = Triple(state.account, state.loadingAccount, state.accountError)
        if (accountBlock != null && renderedAccount != accountSnapshot) {
            renderedAccount = accountSnapshot
            renderAccount(state)
        }
    }

    private fun catalog(state: DashboardState) {
        content.isFocusableInTouchMode = true
        val header = column().apply { setPadding(dp(20), dp(14), dp(20), dp(8)) }
        header.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            searchBack = label("‹", 29, accent, true).apply {
                contentDescription = "Вернуться к каталогу"
                gravity = Gravity.CENTER
                setOnClickListener { model.query("", immediate = true) }
            }.also { addView(it, LinearLayout.LayoutParams(dp(42), dp(48))) }
            heading = label("Главная", 26, bold = true).also { addView(it) }
        })
        search = SearchView(activity).apply {
            isIconifiedByDefault = false
            queryHint = "Марка или модель"
            setBackground(rounded(surface))
            findViewById<TextView>(resources.getIdentifier("search_src_text", "id", "android"))?.apply {
                setTextColor(ink)
                setHintTextColor(muted)
            }
            setQuery(state.query, false)
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextChange(value: String): Boolean {
                    if (!syncingQuery) model.query(value)
                    return true
                }
                override fun onQueryTextSubmit(value: String): Boolean {
                    model.query(value, immediate = true)
                    clearFocus()
                    return true
                }
            })
        }.also { header.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }) }
        content.addView(header)
        content.requestFocus()
        status = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(12), dp(20), 0)
        }.also(content::addView)
        val cars = CarAdapter()
        adapter = cars
        content.addView(RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = cars
            clipToPadding = false
            setPadding(dp(20), 0, dp(20), dp(12))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun settings() {
        val section = scrollSection("Настройки", back = false)
        accountBlock = column().also(section::addView)
        section.addView(button("Мои бронирования") { model.show(DashboardPage.BOOKINGS) })
        section.addView(button("Тема · ${if (dark) "тёмная" else "светлая"}") {
            AlertDialog.Builder(activity).setTitle("Тема")
                .setSingleChoiceItems(arrayOf("Светлая", "Тёмная"), if (dark) 1 else 0) { dialog, index ->
                    dark = index == 1
                    prefs.edit().putBoolean("dark", dark).apply()
                    renderedPage = null
                    render(checkNotNull(model.state.value))
                    dialog.dismiss()
                }.show()
        })
        section.addView(button("Уведомления") {
            val systemSettings = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.packageName)
            activity.startActivity(systemSettings)
        })
        section.addView(button("Подключить свой автомобиль") { model.show(DashboardPage.ADD_CAR) })
        section.addView(button("Помощь") {
            AlertDialog.Builder(activity).setTitle("Помощь")
                .setMessage("Найдите машину по марке или модели. Нажмите «Детали», чтобы посмотреть характеристики и цену.")
                .setPositiveButton("ОК", null).show()
        })
        section.addView(button("Пригласи друга") {
            activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "Посмотри DriveNext: https://github.com/RaYSt0/DriveNext")
            }, "Пригласи друга"))
        })
    }

    private fun profile() {
        val section = scrollSection("Профиль")
        accountBlock = column().also(section::addView)
        section.addView(button("Выйти из профиля", primary = true, action = logout))
    }

    private fun renderAccount(state: DashboardState) {
        val block = accountBlock ?: return
        val profile = state.page == DashboardPage.PROFILE
        val account = state.account
        block.removeAllViews()
        val card = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(surface)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val avatar = ImageView(activity).apply {
            contentDescription = if (profile) "Сменить аватар" else "Аватар пользователя"
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(this@DashboardScreen.background)
            clipToOutline = true
            val bitmap = account?.avatar
            if (bitmap == null) setImageResource(R.drawable.ic_splash) else setImageBitmap(bitmap)
            if (profile) setOnClickListener { if (!state.loadingAccount) pickAvatar() }
        }
        card.addView(avatar, LinearLayout.LayoutParams(dp(64), dp(64)).apply { marginEnd = dp(12) })
        card.addView(column().apply {
            addView(label(account?.name ?: "Профиль пользователя", 17, bold = true))
            addView(label(account?.email.orEmpty(), 14, muted))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (!profile) card.setOnClickListener { model.show(DashboardPage.PROFILE) }
        block.addView(card)
        if (profile) block.addView(button("Сменить аватар", action = pickAvatar).apply { isEnabled = !state.loadingAccount })
        if (state.loadingAccount) block.addView(progress())
        state.accountError?.let {
            block.addView(label(it, 15, muted))
            block.addView(button("Обновить профиль") { model.loadAccount() })
        }
    }

    private fun carPage(state: DashboardState) {
        val details = state.page == DashboardPage.DETAILS
        val section = scrollSection(if (details) "Детали" else "Оформление аренды")
        val car = state.selectedCar ?: return
        section.addView(label(car.title, 24, bold = true))
        section.addView(label(car.characteristics, 16, muted))
        section.addView(label(car.rate, 20, accent, true))
        if (details) section.addView(button("Забронировать", primary = true) { model.show(DashboardPage.RENTAL, car) })
        else section.addView(label("Автомобиль выбран.", 16, muted))
    }

    private fun navigation() = LinearLayout(activity).apply {
        setBackgroundColor(surface)
        val page = renderedPage
        val tabs = listOf(
            Triple("⌂", "Главная", DashboardPage.CATALOG),
            Triple("▤", "Бронирования", DashboardPage.BOOKINGS),
            Triple("⚙", "Настройки", DashboardPage.SETTINGS)
        )
        for ((icon, title, target) in tabs) {
            val selected = when (page) {
                DashboardPage.BOOKINGS -> target == page
                DashboardPage.SETTINGS, DashboardPage.PROFILE, DashboardPage.ADD_CAR -> target == DashboardPage.SETTINGS
                else -> target == DashboardPage.CATALOG
            }
            addView(label("$icon\n$title", 14, if (selected) accent else muted, selected).apply {
                gravity = Gravity.CENTER
                isSelected = selected
                setOnClickListener {
                    if (target == DashboardPage.CATALOG && page == target) model.query("", immediate = true)
                    else model.show(target)
                }
            }, LinearLayout.LayoutParams(0, -1, 1f))
        }
    }

    private fun scrollSection(title: String, back: Boolean = true): LinearLayout {
        val section = column().apply { setPadding(dp(20), dp(12), dp(20), dp(20)) }
        content.addView(ScrollView(activity).apply { addView(section) }, LinearLayout.LayoutParams(-1, -1))
        if (back) section.addView(button("‹ Назад") { model.back() })
        section.addView(label(title, 27, bold = true).apply { setPadding(0, dp(8), 0, dp(16)) })
        return section
    }

    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    private fun label(value: String, size: Int, color: Int = ink, bold: Boolean = false) =
        TextView(activity).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(title: String, primary: Boolean = false, action: () -> Unit) =
        Button(activity).apply {
            text = title
            isAllCaps = false
            minHeight = dp(48)
            setTextColor(if (primary) Color.WHITE else ink)
            backgroundTintList = ColorStateList.valueOf(if (primary) 0xFF5935BE.toInt() else surface)
            setOnClickListener { action() }
        }

    private fun progress() = ProgressBar(activity).apply {
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { gravity = Gravity.CENTER }
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(16).toFloat()
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    private inner class CarAdapter : ListAdapter<Car, CarHolder>(object : DiffUtil.ItemCallback<Car>() {
        override fun areItemsTheSame(old: Car, new: Car) = old.id == new.id
        override fun areContentsTheSame(old: Car, new: Car) = old == new
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = CarHolder()
        override fun onBindViewHolder(holder: CarHolder, position: Int) = holder.bind(getItem(position))
    }

    private inner class CarHolder : RecyclerView.ViewHolder(column()) {
        private val title = label("", 21, bold = true)
        private val info = label("", 15, muted)
        private val price = label("", 18, accent, true)
        private var car: Car? = null

        init {
            (itemView as LinearLayout).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { topMargin = dp(12) }
                setPadding(dp(16), dp(14), dp(16), dp(10))
                background = rounded(surface)
                addView(LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(column().apply {
                        addView(title)
                        addView(info)
                        addView(price)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(ImageView(activity).apply {
                        setImageResource(R.drawable.ic_splash)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(dp(76), dp(76)))
                })
                addView(LinearLayout(activity).apply {
                    addView(button("Детали") { car?.let { model.show(DashboardPage.DETAILS, it) } },
                        LinearLayout.LayoutParams(0, -2, 1f))
                    addView(button("Забронировать", primary = true) { car?.let { model.show(DashboardPage.RENTAL, it) } },
                        LinearLayout.LayoutParams(0, -2, 1.5f))
                })
            }
        }

        fun bind(item: Car) {
            car = item
            title.text = item.title
            info.text = item.characteristics
            price.text = item.rate
        }
    }
}
