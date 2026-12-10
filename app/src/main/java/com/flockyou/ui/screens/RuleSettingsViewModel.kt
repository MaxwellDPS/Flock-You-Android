package com.flockyou.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.BuiltInRuleCategory
import com.flockyou.data.CustomRule
import com.flockyou.data.HeuristicRule
import com.flockyou.data.RuleSettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RuleSettingsViewModel @Inject constructor(
    private val repository: RuleSettingsRepository
) : ViewModel() {

    val settings = repository.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        RuleSettingsRepository.RuleSettings()
    )

    fun toggleCategory(category: BuiltInRuleCategory, enabled: Boolean) {
        viewModelScope.launch {
            repository.setCategoryEnabled(category, enabled)
        }
    }

    // Custom Rule operations
    fun addCustomRule(rule: CustomRule) {
        viewModelScope.launch {
            repository.addCustomRule(rule)
        }
    }

    fun updateCustomRule(rule: CustomRule) {
        viewModelScope.launch {
            repository.updateCustomRule(rule)
        }
    }

    fun deleteCustomRule(ruleId: String) {
        viewModelScope.launch {
            repository.deleteCustomRule(ruleId)
        }
    }

    fun toggleCustomRule(ruleId: String, enabled: Boolean) {
        viewModelScope.launch {
            repository.toggleCustomRule(ruleId, enabled)
        }
    }

    // Heuristic Rule operations
    fun addHeuristicRule(rule: HeuristicRule) {
        viewModelScope.launch {
            repository.addHeuristicRule(rule)
        }
    }

    fun updateHeuristicRule(rule: HeuristicRule) {
        viewModelScope.launch {
            repository.updateHeuristicRule(rule)
        }
    }

    fun deleteHeuristicRule(ruleId: String) {
        viewModelScope.launch {
            repository.deleteHeuristicRule(ruleId)
        }
    }

    fun toggleHeuristicRule(ruleId: String, enabled: Boolean) {
        viewModelScope.launch {
            repository.toggleHeuristicRule(ruleId, enabled)
        }
    }
}
