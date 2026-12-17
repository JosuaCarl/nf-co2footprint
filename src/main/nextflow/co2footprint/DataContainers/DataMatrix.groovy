package nextflow.co2footprint.DataContainers

import groovy.util.logging.Slf4j

import java.nio.file.Files
import java.nio.file.Path

/**
 * DataMatrix / Table Base Class.
 * Implements a 2D data structure with named row and column indices, supporting selection and CSV I/O.
 *
 * @author Josua Carl <josua.carl@uni-tuebingen.de>
 */
@Slf4j
class DataMatrix implements Matrix {
    // The matrix data as a list of lists (rows of columns)
    protected List<List<Object>> data = []
    // Column index mapping (column name -> index)
    protected BiMap<Object, Integer> columnIndex = [:] as BiMap
    protected Object columnIndexName = null
    // Row index mapping (row name -> index)
    protected BiMap<Object, Integer> rowIndex = [:] as BiMap
    protected Object rowIndexName = null

    /**
     * Constructor to initialize DataMatrix with data, columnIndex, and rowIndex.
     * If no indices are provided, defaults to integer ranges.
     *
     * @param data        The data as a list of lists.
     * @param columnIndex The column index as a LinkedHashSet.
     * @param rowIndex    The row index as a LinkedHashSet.
     * @param columnIndexName  A name for the column index.
     * @param rowIndexName    A name for the row index.
     */
    DataMatrix(
            List<List> data,
            BiMap<Object, Integer> columnIndex,
            BiMap<Object, Integer> rowIndex,
            Object columnIndexName = null,
            Object rowIndexName = null
    ) throws IllegalStateException {
        this.data = data
        this.columnIndex = columnIndex
        this.rowIndex = rowIndex
        this.columnIndexName = columnIndexName
        this.rowIndexName = rowIndexName

        // Check integrity
        assertIntegrity()
    }
    
    /**
     * Constructor to initialize DataMatrix with data, columnIndex, and rowIndex.
     * If no indices are provided, defaults to integer ranges.
     *
     * @param data        The data as a list of lists.
     * @param columnIndex The column index as a LinkedHashSet.
     * @param rowIndex    The row index as a LinkedHashSet.
     */
    DataMatrix(
            List<List<Object>> data = [],
            Set<Object> columnIndexSet = null,
            Set<Object> rowIndexSet = null,
            Object columnIndexName = null,
            Object rowIndexName = null
    ) throws IllegalStateException  {
        this(
            data,
            constructIndex(columnIndexSet, data.size() > 0 ? data[0]?.size() : 0),
            constructIndex(rowIndexSet, data.size()),
            columnIndexName,
            rowIndexName
        )
    }
    
    static constructIndex(Set<Object> indexSet, Integer fallbackSize = null) {
        indexSet ?= fallbackSize != null ? new IntRange(0, fallbackSize - 1) : []
        
        BiMap<Object, Integer> index = new BiMap<Object, Integer>()
        indexSet.eachWithIndex { Object columnIdx, Integer i -> index.put(columnIdx, i) }
        
        return index
    }

    DataMatrix copy(
        List<List> data = null,
        BiMap<Object, Integer> columnIndex = null,
        BiMap<Object, Integer> rowIndex = null
    ){
        return new DataMatrix(
            data == null ? this.data : data,
            columnIndex == null ? this.columnIndex : columnIndex,
            rowIndex == null ? this.rowIndex : rowIndex,
        )
    }

    /**
     * Read CSV file and return a DataMatrix object.
     * Handles optional row and column indices.
     *
     * @param path            Path to the CSV file.
     * @param separator       Separator used in the CSV file (default is ',').
     * @param columnIndexPos  Position of the column index in the CSV file (default is 0).
     * @param rowIndexPos     Position of the row index in the CSV file (default is null).
     * @param rowIndexName    Column name for the row index (default is null).
     * @return                A DataMatrix object containing the data from the CSV file.
     */
    static DataMatrix fromCsv(
        Path path, String separator = ',', Integer columnIndexPos = 0, Integer rowIndexPos = 0,
        Object rowIndexName = null
    ) throws IOException {
        // Parse the input char by char to create first data structure
        boolean escaped = false // Track if we are inside a quoted field
        int charInt
        StringBuilder blockCharacters = new StringBuilder()
        String block = null
        Object element = null
        List<List<Object>> data = []
        path.withReader({ Reader reader ->
            List<Object> row = []
            Character character = null
            while ( (charInt = reader.read()) != -1 ){
                character = Character.valueOf(charInt as char)
                if (character == '"'){
                    escaped = !escaped
                }
                else if (character == separator && !escaped) {
                    block = blockCharacters.toString()
                    element = inferTypeOfString(block)

                    // Reset element block
                    blockCharacters = new StringBuilder()
                    
                    // Populate row
                    row.add(element)
                }
                else if (character == '\n' && !escaped) {
                    block = blockCharacters.toString()
                    if(block.endsWith('\r')) {
                        block = block.dropRight(1)
                    }
                    element = inferTypeOfString(block)

                    // Reset element block
                    blockCharacters = new StringBuilder()

                    // Populate row
                    row.add(element)

                    // Populate data with rows
                    data.add(row)
                    
                    // Reset for new row
                    row = []
                }
                else {
                    // Append character 
                    blockCharacters.append(character)
                }
            }
            if (character != '\n') {
                block = blockCharacters.toString()
                element = inferTypeOfString(block)

                // Populate last element of row
                row.add(element)

                // Populate data with rows
                data.add(row)
            }
            assert !escaped, "Unclosed quote -> likely overpopulates last element"
        })
        
        // Define indices
        List<Object> columnIndexList = data.remove(columnIndexPos)
        LinkedHashSet<Object> columnIndex = columnIndexList as LinkedHashSet
        assert columnIndexList.size() == columnIndex.size(), "Row ${columnIndexPos} for column index contains duplicates: `${columnIndexList}`"

        assert rowIndexPos != null || rowIndexName != null, "Specify one of `rowIndexPos` or `rowIndexName`."
        if (rowIndexPos == null) {
            rowIndexPos = columnIndexList.indexOf(rowIndexName)
            assert rowIndexPos >= 0, "Row index column '${rowIndexName}' not found in header ${columnIndexList}"
        }
        rowIndexName = columnIndex.remove(columnIndex[rowIndexPos])

        List<Object> rowIndexList = data.collect( { List<Object> row -> row.remove(rowIndexPos) } )
        LinkedHashSet<Object> rowIndex = rowIndexList as LinkedHashSet
        assert rowIndexList.size() == rowIndex.size(), "Column ${rowIndexPos} for row index contains duplicates: `${rowIndexList}`"

        return new DataMatrix(data, columnIndex, rowIndex, null, rowIndexName)
    }

     // --- Integrity checks ---

    /**
     * Ensure all rows have the same length as the first row.
     * Throws IllegalStateException if not.
     */
    void assertRowLengthEqual() throws IllegalStateException  {
       data.eachWithIndex { List<Object> row, Integer i ->
           if (row.size() != this.data[0].size()) {
               final String message = "Length of row ${i} (${row.size()}) does not match size preceding rows (${this.data[0].size()})."
               log.error(message)
               throw new IllegalStateException(message)
           }
       }
    }

    /**
     * Ensure the number of rows matches the row index size.
     */
    private void assertRowIndexLengthMatches() throws IllegalStateException {
        if (this.data.size() != this.rowIndex.size()) {
            final String message = "Data size ${this.data.size()} does not match rowIndex length ${this.rowIndex.size()}"
            log.error(message)
            throw new IllegalStateException(message)
        }
    }

    /**
     * Ensure the number of columns matches the column index size.
     */
    void assertColumnIndexLengthMatches() throws IllegalStateException  {
        if (this.data.size() == 0 && this.columnIndex.size() != 0) {
            final String message = 'Passed column index without data.'
            log.error(message)
            throw new IllegalStateException(message)
        } else if (this.data.size() > 0 && this.data[0].size() != this.columnIndex.size()) {
            final String message = "Data length ${this.data[0].size()} does not match rowIndex length ${this.columnIndex.size()}"
            log.error(message)
            throw new IllegalStateException(message)
        }
    }

    /**
     * Run all integrity checks for the matrix.
     */
    void assertIntegrity() throws IllegalStateException  {
        assertRowLengthEqual()

        assertRowIndexLengthMatches()
        assertColumnIndexLengthMatches()
    }

    /**
     * Compare two DataMatrix objects for equality (data and indices).
     */
    @Override
    boolean equals(Object other) {
        if ( other == null ) { return false }
        if ( !(other instanceof DataMatrix) ) { return false }
        DataMatrix dm = (DataMatrix) other
        if (this.data == dm.data && this.rowIndex == dm.rowIndex && this.columnIndex == dm.columnIndex) { return true }
        return false
    }

    /**
     * Returns true if the matrix contains any data.
     */
    boolean asBoolean(){
        return this.data.size() != 0 && this.data[0].size() != 0
    }

    /**
     * Helper to collect index positions for a set of keys from a BiMap.
     */
    private static List<Integer> collectIndices(Set<Object> keys, BiMap<Object, Integer> bimap) {
        List<Integer> indices = keys.collect( { key -> bimap.getValue(key) } )
        indices.removeAll( { Integer it -> it == null })
        return indices
    }

    /**
     * Select only the specified rows from the DataMatrix.
     * Returns a new DataMatrix with the selected rows.
     */
    private DataMatrix selectRows(Set<Object> rows){
        final List<Integer> iList = collectIndices(rows, this.rowIndex)
        List<List<Object>> data = this.data[iList]

        return new DataMatrix(data, this.columnIndex.keySet(), rows)
    }

    /**
     * Select only the specified columns from the DataMatrix.
     * Returns a new DataMatrix with the selected columns.
     */
    private DataMatrix selectColumns(Set<Object> columns){
        // Collect indices
        final List<Integer> iList = collectIndices(columns, this.columnIndex)
        List<List<Object>> data = this.data.collect { List<Object> row -> row[iList] }

        return new DataMatrix(data, columns, this.rowIndex.keySet())
    }

    /**
     * Select a submatrix by rows and columns.
     * If no rows or columns are specified, selects all.
     */
    DataMatrix select(
            Set<Object> rows=null,
            Set<Object> columns=null
    ){
        rows = rows ?: this.rowIndex.keySet()
        columns = columns ?: this.columnIndex.keySet()
        return this.selectRows(rows).selectColumns(columns)
    }

    /**
     * Get the matrix data as a list of lists.
     */
    List<List> getData() {
        return this.data
    }

    /**
     * Get the row index BiMap.
     */
    BiMap<Object, Integer> getRowIndex() {
        return this.rowIndex
    }

    /**
     * Get the column index BiMap.
     */
    BiMap<Object, Integer> getColumnIndex() {
        return this.columnIndex
    }

    /**
     * Return the row keys in matrix order.
     */
    Set getOrderedRowKeys() {
        return this.rowIndex.valueSet().sort().collect { Integer i -> this.rowIndex.getKey(i)}
    }

    /**
     * Return the column keys in matrix order.
     */
    Set getOrderedColumnKeys() {
        return this.columnIndex.valueSet().sort().collect { Integer i -> this.columnIndex.getKey(i)}
    }

    /**
     * Searched for the integer index in the 'data' table of a row or column ID.
     *
     * @param rowOrColumnID ID of the row or column
     * @param orientation Orientation of the search, Must be either 'row' or 'column'
     * @param checkOccurrence Whether to throw an error, when the ID is not found
     * @return The integer index, or null if none was found and no error was thrown
     * @throws IllegalArgumentException when no match was found and the occurrence is checked
     */
    Integer getIdx(Object rowOrColumnID, String orientation, boolean checkOccurrence=true) throws IllegalArgumentException {
        BiMap<Object, Integer> index = switch (orientation) {
            case 'row' -> this.rowIndex
            case 'column' -> this.columnIndex
            default -> null
        }

        Integer idx = index?.getValue(rowOrColumnID)

        if (checkOccurrence && idx == null) {
            final String message = "${orientation.capitalize()} ID `${rowOrColumnID}` not found in the ${orientation}-index `${index}`."
            throw new IllegalArgumentException(message)
        }

        return  idx
    }

    /**
     * Get a value from the matrix by row and column.
     * Row and column can be names or integer indices, controlled by rowRawIndex/columnRawIndex.
     */
    Object get(Object rowID, Object columnID, boolean rowRawIndex=false, boolean columnRawIndex=false) {
        Integer rowIdx = rowRawIndex ? rowID as Integer : getIdx(rowID, 'row')
        Integer columnIdx = columnRawIndex ? columnID as Integer : getIdx(columnID, 'column')

        // Return the data at the resolved row and column
        return this.data[rowIdx][columnIdx]
    }

    /**
     * Set a value in the matrix at the specified row and column.
     * Row and column can be names or integer indices, controlled by rowRawIndex/columnRawIndex.
     */
    void set(Object value, Object rowID, Object columnID, boolean rowRawIndex=false, boolean columnRawIndex=false) {
        Integer rowIdx = rowRawIndex ? rowID as Integer : getIdx(rowID, 'row')
        Integer columnIdx = columnRawIndex ? columnID as Integer : getIdx(columnID, 'column')

        data[rowIdx][columnIdx] = value
    }

    /**
     * Put a row into the DataMatrix. If the given rowId is already present, the old row is replaced.
     *
     * @param row List of Objects to be added at the rowId
     * @param rowId ID of the row
     */
    void putRow(List<Object> row, Object rowId) {
        assert row.size() == this.data[0].size()
        Integer rowIdx = getIdx(rowId, 'row', false)

        if (rowIdx != null) {
            data[rowIdx] = row
        }
        else {
            rowIdx = data.size()
            data.add(row)
        }

        this.rowIndex.put(rowId, rowIdx)
    }

    /**
     * Save the matrix data as a CSV file.
     * Handles quoting of values containing the separator.
     */
    void saveCsv(Path path, String separator=',') {        
        BiMap<Object, Integer> sortedCols = this.columnIndex.sortByValues()
        List<Object> header = sortedCols.keySet() as List<Object>
        header.addFirst(rowIndexName)
        
        List<List<Object>> csvData = [header]
        this.data.eachWithIndex { List<Object> row, Integer i ->
            csvData.add([this.rowIndex.getKey(i)] + row)
        }
        
        csvData = csvData.collect({ List<Object> row ->
            row.collect({ Object element ->
                String elementString = element as String
                if (elementString?.contains(separator) || elementString?.contains('\n')) {
                    elementString = '"' + elementString + '"'
                }
                return elementString
            })
        })
        
        List<String> rowString = csvData.collect( { List<String> row -> row.join(separator) })
        String csvString = rowString.join('\n')
        
        final byte[] byteString = csvString.getBytes()

        Files.write(path, byteString)
    }

    /**
     * Infer simple numeric data types from a String.
     * Tries Integer, then BigDecimal, otherwise returns the original String.
     */
    private static def inferTypeOfString(String str) {
        try { return Integer.parseInt(str) } catch(NumberFormatException ignore){ }
        try { return new BigDecimal(str) } catch(NumberFormatException ignore){ }
        return str
    }

    /**
     * Convert the class into a readable / printable String.
     */
    String toString() {
        final LinkedHashSet<Object> sortedColumnsIndex = getOrderedColumnKeys()
        String stringRepresentation = "\t\t${sortedColumnsIndex.toString()}"
        data.eachWithIndex { List<Object> row, Integer i  ->
            stringRepresentation += "\n${this.rowIndex.getKey(i)}\t${row.toString()}"
        }
        return stringRepresentation
    }

    /**
    * Checks if the given DataMatrix contains all required columns.
    * If not, it logs an error and throws an IllegalStateException.
    *
    * @param matrix The DataMatrix to check.
    * @param requiredColumns The list of required column names.
    */
    void checkRequiredColumns(List<String> requiredColumns) {
        Set<Object> matrixColumns = this.columnIndex.keySet()
        if (!matrixColumns.containsAll(requiredColumns)) {
            def missing = requiredColumns - matrixColumns
            log.error("CSV is missing required columns: ${missing}")
            throw new IllegalStateException("CSV is missing required columns: ${missing}")
        }
    }
}
