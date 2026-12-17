package nextflow.co2footprint.DataContainers

import groovy.transform.Canonical

/**
 * A match onto the CI matrix with associated zone and ci value.
 */
@Canonical class CIMatch {
    String zone
    Number value
}