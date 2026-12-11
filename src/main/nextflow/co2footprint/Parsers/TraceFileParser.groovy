package nextflow.co2footprint.Parsers

import groovy.util.logging.Slf4j
import nextflow.co2footprint.Metrics.Bytes
import nextflow.co2footprint.Metrics.Duration
import nextflow.co2footprint.Metrics.Metric
import nextflow.trace.TraceRecord

import java.math.RoundingMode
import java.nio.file.Path
import java.text.SimpleDateFormat

/**
 * A parser for Nextflow execution trace files. If the format is human-readable, some values may be rounded.
 */
@Slf4j
class TraceFileParser {
    /**
     * Check for the right headers in the execution trace file to satisfy requirements of nf-co2footprint postRun feature.
     * 
     * @param headers A list of found headers.
     * @return Check results (true/false)
     */
    static boolean validateExecutionTraceFile(List<String> headers) {
        if (!headers.contains('realtime') && !(headers.contains('start') && headers.contains('complete')) ){
            log.warn('Time-associated headers missing in parsed trace file. Please provide `realtime` or `start` && `complete`.')
            return false
        }

        List<String> cpuHeaders = ['cpus', '%cpu', 'cpu_model']
        cpuHeaders.each { String header ->
            if(!headers.contains(header)){
                log.warn("CPU header ${header} missing in parsed trace file. Please provide values to ${cpuHeaders}.")
                return false
            }
        }
        if( !(headers.contains('memory') || headers.contains('peak_rss')) ){
            log.warn("Please provide `memory` or `peak_rss` in the parsed trace file.")
            return false
        }
        return true
    }
    
    /**
     * Parse the content of a Nextflow trace file in its raw and readable format.
     *
     * @param tracePath Path to the trace file
     * @param delimiter Delimiter of the trace file, default: \t
     * @return A list of all task-specific trace records inferred from the trace file
     */
    static List<TraceRecord> parseTraces(Path tracePath, String delimiter='\t') {
        SimpleDateFormat dateParser = new SimpleDateFormat('yyyy-MM-dd HH:mm:ss.SSS')
        List<String> lines = tracePath.text.readLines()
        List<String> headers = lines.remove(0).split(delimiter)

        validateExecutionTraceFile(headers)

        List<TraceRecord> traceRecords = []
        lines.each { String line ->
            TraceRecord traceRecord = new TraceRecord()
            List<String> entries = line.split(delimiter)
            headers.eachWithIndex { String key, Integer i ->
                Object value = entries[i]

                // Perform readable and raw value parsing
                if (value == TraceRecord.NA) {
                    value = null
                }
                else {
                    value = switch (TraceRecord.FIELDS.get(key)) {
                        case 'mem' -> if (value.endsWith('B')) {
                            List<String> split = value.split(' ')
                            Metric<BigDecimal> bytes = Bytes.of(split[0] as BigDecimal, split[1].dropRight(1)).scale('')
                            bytes.value.toLong()
                        } else {
                            value.toLong()
                        }
                        case 'date' -> {
                            value.matches('\\d+') ? value.toLong() : dateParser.parse(value).toInstant().toEpochMilli()
                        }
                        case 'time' -> {
                            if (value.matches('\\d+')) {
                                value.toLong()
                            } else {
                                Long time = 0
                                value.split(' ').each { String timePart ->
                                    String numeric = timePart.find('\\d+[.]?\\d*')
                                    Metric<BigDecimal> timeStep = Duration.of(numeric.toDouble(), timePart.replace(numeric, '')).scale('ms')
                                    time += timeStep.value.toLong()
                                }
                                time
                            }
                        }
                        case 'perc' -> value.replace('%', '') as BigDecimal
                        case 'num' -> value as BigDecimal
                        default -> value
                    }
                }

                // Include the entry into the trace record
                traceRecord.put(key, value)
            }

            // Add additional entries
            if (!traceRecord.get('process')) {
                traceRecord.put('process', traceRecord.get('name'))
            }

            // Add to collection of trace records
            traceRecords.add(traceRecord)
        }

        return traceRecords
    }

    static Object inferTraceValue(
            TraceRecord traceRecord,
            String key,
            TraceRecord previousTraceRecord,
            Integer remainingRecursions=null
    ){
        // Return entry if already present
        Object value = traceRecord.get(key)
        if (value != null) {
            return value
        }
        
        // Check for recursion depth and prepare it
        if (remainingRecursions != null && remainingRecursions < 1) {
            return null
        }
        Closure inferTraceValueRecursion = { String recursionKey, Integer maxDepth ->
            inferTraceValue(traceRecord, recursionKey, previousTraceRecord, remainingRecursions - 1 ?: maxDepth)
        }

        value = switch (key) {
            case 'task_id' -> {
                previousTraceRecord?.get('task_id') + 1 ?: 0
            }
            case 'status' -> {
                'SUBMITTED'
            }
            case 'name' -> {
                TraceRecord.NA
            }
            case 'submit' -> {
                Long complete = inferTraceValueRecursion.call('complete', 2) as Long
                Long duration = inferTraceValueRecursion.call('duration', 2) as Long
                if (duration && complete) {
                    complete - duration
                }
            }
            case 'start' -> {
                Long complete = inferTraceValueRecursion.call('complete', 2) as Long
                Long realtime = inferTraceValueRecursion.call('realtime', 2) as Long
                if (realtime && complete) {
                    complete - realtime
                }
            }
            case 'complete' -> {
                Long start = inferTraceValueRecursion.call('start', 2) as Long
                Long realtime = inferTraceValueRecursion.call('realtime', 2) as Long
                if (realtime && start) {
                    start + realtime
                }

                Long submit = inferTraceValueRecursion.call('submit', 2) as Long
                Long duration = inferTraceValueRecursion.call('duration', 2) as Long
                if (duration && submit) {
                    submit + duration
                }
            }
            case 'duration' -> {
                Long submit = inferTraceValueRecursion.call('submit', 2) as Long
                Long complete = inferTraceValueRecursion.call('complete', 2) as Long
                if (submit && complete) {
                    complete - submit
                }
            }
            case 'realtime' -> {
                Long start = inferTraceValueRecursion.call('start', 2) as Long
                Long complete = inferTraceValueRecursion.call('complete', 2) as Long
                if (start && complete) {
                    complete - start
                }
            }
            case 'cpus' -> {
                (traceRecord?.get('%cpu') as BigDecimal / 100).setScale(0, RoundingMode.UP)
            }

            default -> null
        }

        return value
    }
    
    static TraceRecord complementTraceRecord(TraceRecord traceRecord, TraceRecord previousTraceRecord) {
        Map<String, Object> newTraceValues = traceRecord.FIELDS.collectEntries { String key, String type ->
            [key, inferTraceValue(traceRecord, key, previousTraceRecord)]
        }
        
        traceRecord.store.putAll(newTraceValues)
        
        return traceRecord
    }
    
    static List<TraceRecord> complementTraceRecords(List<TraceRecord> traceRecords) {
        List<TraceRecord> newTraceRecords = new ArrayList<>(traceRecords.size())
        TraceRecord previousTraceRecord = null
        for (TraceRecord oldTraceRecord : traceRecords) {
            TraceRecord newTraceRecord = complementTraceRecord(oldTraceRecord, previousTraceRecord)
            newTraceRecords.add(newTraceRecord)

            previousTraceRecord = newTraceRecord
        }
        
        return newTraceRecords
    }
}
