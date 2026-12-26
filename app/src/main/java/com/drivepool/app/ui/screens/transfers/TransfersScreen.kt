package com.drivepool.app.ui.screens.transfers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.drivepool.app.data.local.entity.TransferJobEntity
import com.drivepool.app.data.local.entity.TransferState
import com.drivepool.app.domain.model.formatBytes

@Composable
fun TransfersScreen(
    viewModel: TransfersViewModel,
    modifier: Modifier = Modifier
) {
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Background Transfers",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (jobs.any { it.state == TransferState.COMPLETED.name }) {
                TextButton(onClick = viewModel::clearCompleted) {
                    Text("Clear Completed")
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        if (jobs.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No uploads or downloads queued yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(jobs, key = { it.jobId }) { job ->
                    TransferJobCard(
                        job = job,
                        onRetry = { viewModel.retryJob(job) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferJobCard(
    job: TransferJobEntity,
    onRetry: () -> Unit
) {
    val fraction = if (job.totalBytes <= 0L) {
        0f
    } else {
        (job.bytesTransferred.toFloat() / job.totalBytes.toFloat()).coerceIn(0f, 1f)
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${job.direction}: ${job.fileName}",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = job.state.replace('_', ' '),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (job.state == TransferState.FAILED.name) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            }

            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))

            val chunkNote = if (job.totalChunks > 1) {
                " • Split ${job.totalChunks} parts"
            } else {
                ""
            }
            Text(
                text = "${formatBytes(job.bytesTransferred)} / ${formatBytes(job.totalBytes)}$chunkNote",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            job.errorMessage?.let { err ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (job.state == TransferState.FAILED.name || job.state == TransferState.PAUSED_RETRY.name) {
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = onRetry) {
                    Text("Resume / Retry")
                }
            }
        }
    }
}
