package dev.andreicosovan.tempustrace.ui.dashboard

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.andreicosovan.tempustrace.data.UserPreferencesRepository
import dev.andreicosovan.tempustrace.data.WorkDayRepository
import dev.andreicosovan.tempustrace.data.WorkDayWithBreaks
import dev.andreicosovan.tempustrace.data.WorkStats
import dev.andreicosovan.tempustrace.data.WorkTimeCalculator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.temporal.WeekFields
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val workDayRepository: WorkDayRepository,
    private val userPreferencesRepository: UserPreferencesRepository
) : ViewModel() {

    private val _workStats = MutableLiveData(WorkStats())
    val workStats: LiveData<WorkStats> = _workStats

    private val _recentWorkDays = MutableLiveData<List<WorkDayWithBreaks>>(emptyList())
    val recentWorkDays: LiveData<List<WorkDayWithBreaks>> = _recentWorkDays

    private val _loading = MutableLiveData(true)
    val loading: LiveData<Boolean> = _loading

    init {
        viewModelScope.launch {
            combine(
                workDayRepository.observeWorkDaysWithBreaks(),
                userPreferencesRepository.userPreferencesFlow
            ) { days, preferences ->
                val weekStart = WeekFields.of(Locale.getDefault()).firstDayOfWeek
                days to WorkTimeCalculator.stats(days, preferences, LocalDate.now(), weekStart)
            }.collect { (days, stats) ->
                _recentWorkDays.value = days
                _workStats.value = stats
                _loading.value = false
            }
        }
    }

    fun deleteWorkDay(workDayId: Long) {
        viewModelScope.launch {
            workDayRepository.deleteWorkDay(workDayId)
        }
    }

    fun restoreWorkDay(entry: WorkDayWithBreaks) {
        viewModelScope.launch {
            workDayRepository.restoreWorkDay(entry)
        }
    }
}
