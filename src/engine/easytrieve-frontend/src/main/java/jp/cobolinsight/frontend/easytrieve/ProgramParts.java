package jp.cobolinsight.frontend.easytrieve;

import jp.cobolinsight.core.easytrieve.EasytrieveActivity;
import jp.cobolinsight.core.easytrieve.EasytrieveField;
import jp.cobolinsight.core.easytrieve.EasytrieveFile;
import jp.cobolinsight.core.easytrieve.EasytrieveProcedure;
import jp.cobolinsight.core.easytrieve.EasytrieveReport;
import jp.cobolinsight.core.easytrieve.EasytrieveStatement;
import jp.cobolinsight.core.source.SourcePosition;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The parts of an Easytrieve program under construction: files, procedures, reports and activities. */
final class ProgramParts {

    private ProgramParts() {
    }

    static final class FileBuilder {
        final String name;
        String organisation = "SEQUENTIAL";
        Optional<String> recordFormat = Optional.empty();
        Optional<Integer> recordLength = Optional.empty();
        boolean table;
        boolean instreamTable;
        Optional<Integer> tableEntries = Optional.empty();
        List<String> options = List.of();
        final List<EasytrieveField> fields = new ArrayList<>();
        final List<String> tables = new ArrayList<>();
        SourcePosition position;
        int nextFree = 1;
        boolean rowsSkipped;

        FileBuilder(String name) {
            this.name = name;
        }

        EasytrieveFile build() {
            return new EasytrieveFile(name, organisation, recordFormat, recordLength, table,
                    instreamTable, tableEntries, options, fields, tables, position);
        }
    }

    static final class ProcedureBuilder {
        final String name;
        final SourcePosition position;
        final List<EasytrieveStatement> statements = new ArrayList<>();

        ProcedureBuilder(String name, SourcePosition position) {
            this.name = name;
            this.position = position;
        }

        EasytrieveProcedure build() {
            return new EasytrieveProcedure(name, statements, position);
        }
    }

    static final class ReportBuilder {
        final String name;
        final EasytrieveStatement header;
        final List<EasytrieveStatement> statements = new ArrayList<>();
        final List<EasytrieveProcedure> procedures = new ArrayList<>();

        ReportBuilder(String name, EasytrieveStatement header) {
            this.name = name;
            this.header = header;
        }

        EasytrieveReport build() {
            return new EasytrieveReport(name, header, statements, procedures,
                    positionOf(header));
        }
    }

    static final class ActivityBuilder {
        final String kind;
        final EasytrieveStatement header;
        List<String> input = List.of();
        Optional<String> name = Optional.empty();
        final List<EasytrieveStatement> statements = new ArrayList<>();
        final List<EasytrieveProcedure> procedures = new ArrayList<>();
        final List<ReportBuilder> reports = new ArrayList<>();

        ActivityBuilder(String kind, EasytrieveStatement header) {
            this.kind = kind;
            this.header = header;
        }

        EasytrieveActivity build() {
            return new EasytrieveActivity(kind, header, input, name, statements, procedures,
                    reports.stream().map(ReportBuilder::build).toList(), positionOf(header));
        }
    }

    static SourcePosition positionOf(EasytrieveStatement statement) {
        return new SourcePosition(statement.file(), statement.line(), 1,
                SourcePosition.UNKNOWN_BYTE_OFFSET);
    }
}
