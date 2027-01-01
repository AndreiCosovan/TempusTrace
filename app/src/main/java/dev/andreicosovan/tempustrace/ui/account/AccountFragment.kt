package dev.andreicosovan.tempustrace.ui.account

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.NumberPicker
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import dev.andreicosovan.tempustrace.BuildConfig
import dev.andreicosovan.tempustrace.R
import dev.andreicosovan.tempustrace.data.WorkTimeCalculator
import dev.andreicosovan.tempustrace.databinding.FragmentAccountBinding
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale


@AndroidEntryPoint
class AccountFragment : Fragment() {

    private var _binding: FragmentAccountBinding? = null
    private val binding get() = _binding!!
    private val viewModel: AccountViewModel by viewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAccountBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Set version text
        binding.textAppVersion.text = getString(R.string.version_template, BuildConfig.VERSION_NAME)

        setupClickListeners()
        observeViewModel()
    }

    private fun setupClickListeners() {
        // Time pickers
        binding.editWorkStart.setOnClickListener {
            showTimePickerDialog(binding.editWorkStart.text.toString()) { time ->
                binding.editWorkStart.setText(time)
            }
        }

        binding.editWorkEnd.setOnClickListener {
            showTimePickerDialog(binding.editWorkEnd.text.toString()) { time ->
                binding.editWorkEnd.setText(time)
            }
        }

        // Number pickers for break durations
        binding.editFirstBreak.setOnClickListener {
            showNumberPickerDialog(
                "First Break Duration",
                binding.editFirstBreak.text.toString().toIntOrNull() ?: 18
            ) { value ->
                binding.editFirstBreak.setText(value.toString())
            }
        }

        binding.editSecondBreak.setOnClickListener {
            showNumberPickerDialog(
                "Second Break Duration",
                binding.editSecondBreak.text.toString().toIntOrNull() ?: 36
            ) { value ->
                binding.editSecondBreak.setText(value.toString())
            }
        }

        // Save button
        binding.buttonSaveSettings.setOnClickListener {
            saveSettings()
        }

        binding.buttonSignIn.setOnClickListener {
            viewModel.signIn(requireActivity())
        }
        binding.buttonSyncNow.setOnClickListener {
            viewModel.syncNow()
        }
        binding.buttonSignOut.setOnClickListener {
            viewModel.signOut()
        }
        binding.buttonDeleteAccount.setOnClickListener {
            confirmDeleteAccount()
        }
    }

    // In AccountFragment.kt, update the observeViewModel() function:

    private fun observeViewModel() {
        viewModel.preferences.observe(viewLifecycleOwner) { preferences ->
            binding.editWorkStart.setText(preferences.defaultWorkStartTime)
            binding.editWorkEnd.setText(preferences.defaultWorkEndTime)
            binding.editFirstBreak.setText(preferences.defaultFirstBreakDuration.toString())
            binding.editSecondBreak.setText(preferences.defaultSecondBreakDuration.toString())
            binding.editDailyTarget.setText(preferences.dailyTargetMinutes.toString())
        }

        viewModel.saveStatus.observe(viewLifecycleOwner) { result ->
            result?.let {
                Snackbar.make(
                    binding.root,
                    result.message,
                    if (result.success) Snackbar.LENGTH_SHORT else Snackbar.LENGTH_LONG
                ).show()
                viewModel.resetSaveStatus()
            }
        }

        viewModel.cloudSyncState.observe(viewLifecycleOwner) { state ->
            bindCloudSync(state)
        }
    }

    private fun bindCloudSync(state: CloudSyncState) {
        val signedIn = state.signedIn
        binding.containerSignedOut.isVisible = !signedIn
        binding.containerSignedIn.isVisible = signedIn
        binding.buttonSignIn.isEnabled = state.configured && !state.busy
        binding.buttonSyncNow.isEnabled = !state.busy
        binding.buttonSignOut.isEnabled = !state.busy
        binding.buttonDeleteAccount.isEnabled = !state.busy
        if (signedIn) {
            binding.textCloudEmail.text = getString(R.string.cloud_email, state.email.orEmpty())
            binding.textCloudPlan.text = getString(R.string.cloud_plan, state.plan.orEmpty())
        }
        binding.textCloudStatus.text = cloudStatusText(state)
    }

    private fun cloudStatusText(state: CloudSyncState): String {
        if (state.busy) return getString(R.string.cloud_syncing)
        if (!state.signedIn && !state.configured) return getString(R.string.cloud_not_configured)
        if (!state.message.isNullOrBlank()) return state.message
        if (state.signedIn) {
            val syncedAt = state.lastSyncAt ?: return getString(R.string.cloud_never_synced)
            val formatted = Instant.ofEpochMilli(syncedAt)
                .atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
            return getString(R.string.cloud_last_synced, formatted)
        }
        return getString(R.string.cloud_signed_out_hint)
    }

    private fun confirmDeleteAccount() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.cloud_delete_title)
            .setMessage(R.string.cloud_delete_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.cloud_delete_keep_local) { _, _ ->
                viewModel.deleteCloudAccount(deleteLocalWorkHistory = false)
            }
            .setNeutralButton(R.string.cloud_delete_and_local) { _, _ ->
                viewModel.deleteCloudAccount(deleteLocalWorkHistory = true)
            }
            .show()
    }

    private fun showTimePickerDialog(
        currentTime: String,
        onTimeSelected: (String) -> Unit
    ) {
        val hour: Int
        val minute: Int

        if (currentTime.matches(Regex("\\d{2}:\\d{2}"))) {
            val parts = currentTime.split(":")
            hour = parts[0].toInt()
            minute = parts[1].toInt()
        } else {
            val calendar = Calendar.getInstance()
            hour = calendar.get(Calendar.HOUR_OF_DAY)
            minute = calendar.get(Calendar.MINUTE)
        }

        TimePickerDialog(
            requireContext(),
            { _, selectedHour, selectedMinute ->
                val formattedTime = String.format(
                    Locale.getDefault(),
                    "%02d:%02d",
                    selectedHour,
                    selectedMinute
                )
                onTimeSelected(formattedTime)
            },
            hour,
            minute,
            true
        ).show()
    }

    private fun showNumberPickerDialog(
        title: String,
        currentValue: Int,
        onValueSelected: (Int) -> Unit
    ) {
        val numberPicker = NumberPicker(requireContext()).apply {
            minValue = 0
            maxValue = WorkTimeCalculator.MAX_BREAK_MINUTES
            value = currentValue.coerceIn(0, WorkTimeCalculator.MAX_BREAK_MINUTES)
        }

        AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setView(numberPicker)
            .setPositiveButton("OK") { _, _ ->
                onValueSelected(numberPicker.value)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveSettings() {
        val startTime = binding.editWorkStart.text.toString()
        val endTime = binding.editWorkEnd.text.toString()
        val firstBreakDuration = binding.editFirstBreak.text.toString().toIntOrNull() ?: 18
        val secondBreakDuration = binding.editSecondBreak.text.toString().toIntOrNull() ?: 36
        val dailyTargetMinutes = binding.editDailyTarget.text.toString().toIntOrNull()

        // Input validation
        if (startTime.isEmpty() || endTime.isEmpty()) {
            Snackbar.make(
                binding.root,
                "Please enter valid times",
                Snackbar.LENGTH_SHORT
            ).show()
            return
        }
        if (dailyTargetMinutes == null ||
            dailyTargetMinutes < 1 ||
            dailyTargetMinutes > WorkTimeCalculator.MAX_DAILY_TARGET_MINUTES
        ) {
            Snackbar.make(
                binding.root,
                getString(R.string.daily_target_invalid),
                Snackbar.LENGTH_SHORT
            ).show()
            return
        }

        viewModel.savePreferences(
            startTime,
            endTime,
            firstBreakDuration,
            secondBreakDuration,
            dailyTargetMinutes
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}