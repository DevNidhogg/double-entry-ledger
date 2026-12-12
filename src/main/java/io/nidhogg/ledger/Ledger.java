package io.nidhogg.ledger;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.zip.CRC32;
import static java.nio.file.StandardOpenOption.*;
import static java.nio.file.StandardCopyOption.*;

/** Single-owner, single-currency double-entry journal; amounts are integer minor units. */
public final class Ledger implements AutoCloseable {
    public record Line(String account, long debit, long credit) {
        public Line { valid(account); if (debit < 0 || credit < 0 || (debit == 0) == (credit == 0)) throw new IllegalArgumentException("Exactly one positive side required"); }
    }
    public record Entry(String id, Instant created, String reversalOf, List<Line> lines) {
        public Entry { valid(id); Objects.requireNonNull(created); Objects.requireNonNull(reversalOf); lines=List.copyOf(lines); check(lines); }
    }
    private static final int MAGIC=0x4c454431, MAX=10000, MAX_BYTES=32*1024*1024;
    private final Path root, journal; private final FileChannel channel; private final FileLock lock;
    private List<Entry> entries; private boolean closed;
    public Ledger(Path root) throws IOException {
        Files.createDirectories(root); this.root=root.toRealPath(); journal=this.root.resolve("journal.bin");
        channel=FileChannel.open(this.root.resolve("owner.lock"),CREATE,WRITE); FileLock l=null;
        try { l=channel.tryLock(); if(l==null)throw new IOException("Ledger already open"); entries=read(); }
        catch(IOException|RuntimeException e){try{if(l!=null)l.release();}finally{channel.close();}throw e;} lock=l;
    }
    private static void valid(String id){if(id==null||!id.matches("[A-Za-z0-9_.:-]{1,100}"))throw new IllegalArgumentException("Invalid identifier");}
    private static void check(List<Line> lines){if(lines.size()<2||lines.size()>100)throw new IllegalArgumentException("2..100 lines");long d=0,c=0;Set<String> accounts=new HashSet<>();for(Line l:lines){d=Math.addExact(d,l.debit);c=Math.addExact(c,l.credit);accounts.add(l.account);}if(d!=c||accounts.size()<2)throw new IllegalArgumentException("Unbalanced posting or fewer than two accounts");}
    private void open(){if(closed)throw new IllegalStateException("Closed ledger");}
    public synchronized Entry post(String id,List<Line> lines)throws IOException {open();return add(new Entry(id,Instant.ofEpochMilli(System.currentTimeMillis()),"",lines));}
    public synchronized Entry reverse(String id,String original)throws IOException {
        open();Entry e=entries.stream().filter(x->x.id.equals(original)).findFirst().orElseThrow(()->new IllegalArgumentException("Unknown transaction"));
        if(!e.reversalOf.isEmpty())throw new IllegalArgumentException("Cannot reverse a reversal");
        return add(new Entry(id,Instant.ofEpochMilli(System.currentTimeMillis()),original,e.lines.stream().map(x->new Line(x.account,x.credit,x.debit)).toList()));
    }
    private Entry add(Entry e)throws IOException {
        for(Entry old:entries)if(old.id.equals(e.id)){if(old.lines.equals(e.lines)&&old.reversalOf.equals(e.reversalOf))return old;throw new IllegalArgumentException("Conflicting transaction ID");}
        if(!e.reversalOf.isEmpty()&&entries.stream().anyMatch(x->x.reversalOf.equals(e.reversalOf)))throw new IllegalArgumentException("Already reversed");
        if(entries.size()>=MAX)throw new IllegalStateException("Journal capacity reached");
        var next=new ArrayList<>(entries);next.add(e);balances(next);write(next);entries=List.copyOf(next);return e;
    }
    private static Map<String,Long> balances(List<Entry> es){Map<String,Long> m=new TreeMap<>();for(Entry e:es)for(Line l:e.lines)m.merge(l.account,Math.subtractExact(l.debit,l.credit),Math::addExact);return Collections.unmodifiableMap(m);}
    public synchronized Map<String,Long> balances(){open();return balances(entries);}
    public synchronized List<Entry> history(){open();return List.copyOf(entries);}
    private List<Entry> read()throws IOException {
        if(!Files.exists(journal))return List.of(); long size=Files.size(journal);if(size<16||size>MAX_BYTES)throw new IOException("Invalid journal size");byte[] bytes=Files.readAllBytes(journal);CRC32 crc=new CRC32();crc.update(bytes,0,bytes.length-8);
        try(var in=new DataInputStream(new ByteArrayInputStream(bytes))){if(in.readInt()!=MAGIC)throw new IOException("Invalid format");int n=in.readInt();if(n<0||n>MAX)throw new IOException("Invalid count");var es=new ArrayList<Entry>();var ids=new HashMap<String,Entry>();var reversed=new HashSet<String>();for(int i=0;i<n;i++){String id=in.readUTF();Instant t=Instant.ofEpochMilli(in.readLong());String rev=in.readUTF();int k=in.readInt();if(k<2||k>100)throw new IOException("Invalid lines");var ls=new ArrayList<Line>();for(int j=0;j<k;j++)ls.add(new Line(in.readUTF(),in.readLong(),in.readLong()));Entry e=new Entry(id,t,rev,ls);if(ids.containsKey(id))throw new IOException("Duplicate id");if(!rev.isEmpty()){Entry old=ids.get(rev);if(old==null||!old.reversalOf.isEmpty()||!reversed.add(rev)||!ls.equals(old.lines.stream().map(x->new Line(x.account,x.credit,x.debit)).toList()))throw new IOException("Invalid reversal");}ids.put(id,e);es.add(e);}if(in.readLong()!=crc.getValue()||in.read()!=-1)throw new IOException("Checksum mismatch");balances(es);return List.copyOf(es);}catch(RuntimeException e){throw new IOException("Invalid journal",e);}
    }
    private void write(List<Entry> es)throws IOException {
        var buffer=new ByteArrayOutputStream();try(var out=new DataOutputStream(buffer)){out.writeInt(MAGIC);out.writeInt(es.size());for(Entry e:es){out.writeUTF(e.id);out.writeLong(e.created.toEpochMilli());out.writeUTF(e.reversalOf);out.writeInt(e.lines.size());for(Line l:e.lines){out.writeUTF(l.account);out.writeLong(l.debit);out.writeLong(l.credit);}if(buffer.size()>MAX_BYTES-8)throw new IOException("Journal capacity reached");}CRC32 crc=new CRC32();crc.update(buffer.toByteArray());out.writeLong(crc.getValue());}
        Path tmp=Files.createTempFile(root,"journal-",".tmp");try{try(var ch=FileChannel.open(tmp,WRITE)){var b=java.nio.ByteBuffer.wrap(buffer.toByteArray());while(b.hasRemaining())ch.write(b);ch.force(true);}Files.move(tmp,journal,ATOMIC_MOVE,REPLACE_EXISTING);try(var dir=FileChannel.open(root,READ)){dir.force(true);}catch(IOException|UnsupportedOperationException|SecurityException ignored){}}finally{Files.deleteIfExists(tmp);}
    }
    public synchronized void close()throws IOException {if(!closed){closed=true;try{lock.release();}finally{channel.close();}}}
}
