package io.nidhogg.ledger;
import java.nio.file.Path;
import java.util.List;
public class Main {
    public static void main(String[] args)throws Exception {
        if(args.length!=1){System.out.println("Usage: java -jar dist/app.jar LEDGER_DIRECTORY");return;}
        try(var ledger=new Ledger(Path.of(args[0]))){
            ledger.post("sale-001",List.of(new Ledger.Line("cash",15000,0),new Ledger.Line("sales",0,15000)));
            System.out.println(ledger.balances());
            ledger.history().forEach(System.out::println);
        }
    }
}
