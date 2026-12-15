package com.example.ptucampussync.data

import com.google.gson.annotations.SerializedName

data class CampusData(
    @SerializedName("university") val university: String,
    @SerializedName("buildings") val buildings: List<Building>,
    @SerializedName("sample_schedules") val sampleSchedules: List<ScheduleItem>
)

data class Building(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("floors") val floors: List<Floor>,
    @SerializedName("gps_anchors") val gpsAnchors: List<GpsAnchor>? = null
)

data class Floor(
    @SerializedName("floor") val floor: Int,
    @SerializedName("rooms") val rooms: List<Room>
)

data class Room(
    @SerializedName("code") val code: String,
    @SerializedName("name") val name: String,
    @SerializedName("x") val x: Int,
    @SerializedName("y") val y: Int
)

data class ScheduleItem(
    @SerializedName("id") val id: String,
    @SerializedName("title") val title: String,
    @SerializedName("building") val building: String,
    @SerializedName("room") val room: String,
    @SerializedName("time") val time: String,
    @SerializedName("timestamp") val timestamp: String
)

data class GpsAnchor(
    @SerializedName("name") val name: String,
    @SerializedName("x") val x: Int,
    @SerializedName("y") val y: Int,
    @SerializedName("lat") val lat: Double?,
    @SerializedName("lon") val lon: Double?
)
