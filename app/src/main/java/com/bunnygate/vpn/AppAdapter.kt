package com.bunnygate.vpn

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

data class AppEntry(val pkg: String, val label: String, var checked: Boolean)

class AppAdapter(
    private val pm: PackageManager,
    private val onToggle: (AppEntry) -> Unit,
) : RecyclerView.Adapter<AppAdapter.VH>() {

    private var items: List<AppEntry> = emptyList()
    private var allItems: List<AppEntry> = emptyList()

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<AppEntry>, reset: Boolean = false) {
        if (reset) allItems = list
        items = list
        notifyDataSetChanged()
    }

    fun checkedPackages(): Set<String> = allItems.filter { it.checked }.map { it.pkg }.toSet()

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.appIcon)
        val name: TextView = view.findViewById(R.id.appName)
        val check: CheckBox = view.findViewById(R.id.appCheck)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        holder.name.text = entry.label
        holder.check.setOnCheckedChangeListener(null)
        holder.check.isChecked = entry.checked
        runCatching { holder.icon.setImageDrawable(pm.getApplicationIcon(entry.pkg)) }
        holder.check.setOnCheckedChangeListener { _, checked ->
            entry.checked = checked
            onToggle(entry)
        }
        holder.itemView.setOnClickListener { holder.check.toggle() }
    }

    override fun getItemCount(): Int = items.size
}