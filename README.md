# Double Entry Ledger

A persistent Java component for balanced accounting postings, reproducible balances and audit history. Intended for local backend integration, not certified banking software.

## Build and run

Java 17+. Run `./build.sh` or `build.bat` to produce `dist/app.jar`. Maven coordinates: `io.nidhogg:double-entry-ledger:1.0.0`.

```sh
java -jar dist/app.jar ledger-data
```

The CLI posts an example sale. Re-running it with the same ID is idempotent.

## Integration

```java
import io.nidhogg.ledger.Ledger;
import java.nio.file.Path;
import java.util.List;

try (var ledger = new Ledger(Path.of("ledger-data"))) {
    ledger.post("order-42", List.of(
        new Ledger.Line("cash", 12500, 0),
        new Ledger.Line("revenue", 0, 12500)
    ));
    ledger.reverse("refund-42", "order-42");
    System.out.println(ledger.balances());
}
```

Amounts are integer minor units in a single currency, not floating-point values. A balance is debit minus credit; credit-normal accounts can have negative balances. Every posting requires two or more accounts and equal debit and credit totals. Checked arithmetic rejects overflow. An identical transaction ID returns the original record; conflicting reuse fails. Reversal adds opposite lines and retains the original history. Each original can be reversed once.

```mermaid
flowchart TD
    A[Posting] --> B[Validate balance and idempotency]
    B --> C[Recompute balances]
    C --> D[Force CRC32 snapshot]
    D --> E[Atomic replacement]
    E --> F[Publish immutable journal]
```

## Architecture and limitations

Ledger.java owns immutable entry records, validation, balance aggregation, locking and persistence. Main.java is the CLI adapter. Synchronized methods serialize threads; a filesystem lock excludes another owner process. A temporary binary snapshot is forced and atomically moved into place before memory state is changed. No non-atomic fallback or Java object deserialization is used. Directory synchronization is best effort. CRC32 detects accidental corruption, not tampering. History is append-only through the API, not immutable against an administrator.

Each post rewrites the journal: O(L log A) time for L retained lines and A accounts, plus O(L) encoded storage. Limits: 10,000 entries, 100 lines per entry, 32 MiB snapshot. No currency conversion, overdraft policy, chart of accounts, authorization or distributed operation. Real power-loss durability depends on filesystem semantics.

The Java 17 build, posting, reversal, rejection and reopen checks were exercised with JDK 21. Native Windows behavior and Maven builds were not verified. Compile the JAR locally using the supplied scripts.
