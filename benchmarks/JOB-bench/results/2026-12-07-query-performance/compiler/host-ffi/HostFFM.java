import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

public final class HostFFM implements AutoCloseable {
    private final Arena library = Arena.ofConfined();
    private final MethodHandle query;
    private final MethodHandle close;
    private final MethodHandle reset;
    private final MethodHandle calls;
    private final MethodHandle nanos;
    private final MemorySegment handle;

    public HostFFM(String path, String store) throws Throwable {
        try {
            var symbols = SymbolLookup.libraryLookup(Path.of(path), library);
            var open = bind(symbols, "dtlv_bulk_open", FunctionDescriptor.of(ADDRESS, ADDRESS));
            close = bind(symbols, "dtlv_bulk_close", FunctionDescriptor.ofVoid(ADDRESS));
            query = bind(symbols, "dtlv_bulk_query", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
            reset = bind(symbols, "dtlv_job_clock_reset", FunctionDescriptor.ofVoid());
            calls = bind(symbols, "dtlv_job_clock_calls", FunctionDescriptor.of(JAVA_LONG));
            nanos = bind(symbols, "dtlv_job_clock_ns", FunctionDescriptor.of(JAVA_LONG));
            try (var input = Arena.ofConfined()) {
                handle = (MemorySegment) open.invokeExact(input.allocateFrom(store));
                if (handle.equals(MemorySegment.NULL)) {
                    throw new IllegalStateException("dtlv_bulk_open failed");
                }
            }
        } catch (Throwable error) {
            library.close();
            throw error;
        }
    }

    private static MethodHandle bind(SymbolLookup symbols, String name, FunctionDescriptor type) {
        return Linker.nativeLinker().downcallHandle(symbols.find(name).orElseThrow(), type);
    }

    public String query(String plan) throws Throwable {
        try (var input = Arena.ofConfined()) {
            var reply = (MemorySegment) query.invokeExact(handle, input.allocateFrom(plan));
            return reply.reinterpret(Long.MAX_VALUE).getString(0);
        }
    }

    public void resetClock() throws Throwable { reset.invokeExact(); }
    public long calls() throws Throwable { return (long) calls.invokeExact(); }
    public long nanos() throws Throwable { return (long) nanos.invokeExact(); }

    @Override
    public void close() throws Exception {
        try {
            close.invokeExact(handle);
        } catch (Throwable error) {
            throw new IllegalStateException("dtlv_bulk_close failed", error);
        } finally {
            library.close();
        }
    }
}
