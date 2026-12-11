alias Zkfol.{Statement, Pipeline, Lay, Uair, Interpretation, Spend}
out = System.fetch_env!("OUT")

limbs = fn pre -> for i <- 1..8, do: "#{pre}#{i}" end
s = limbs.("s"); c = limbs.("c"); b = limbs.("b")
# Beneficiary script hash, as eight 32-bit words fixed in the rule.
ben = for i <- 1..8, do: 0x9000_0000 + i * 7919
public = ~w(h next v v2 next2 pv) ++ s ++ c ++ b
params = public ++ ~w(hi lo ph pl)

src = """
defmodule VestFull do
  use Zkfol.Lang
  def rule(cap, period) do
    rel :vest do
      vest(#{Enum.join(params, ", ")}) do
        h >= next
        v = v2 + pv
        pv = 1 + ph * 4294967296 + pl
        ph >= 0
        pl >= 0
        pl < 4294967296
        ^cap = pv + hi * 4294967296 + lo
        hi >= 0
        lo >= 0
        lo < 4294967296
        next2 = next + ^period
#{Enum.map_join(Enum.zip(c, s), "\n", fn {x, y} -> "        #{x} = #{y}" end)}
#{Enum.map_join(Enum.zip(b, ben), "\n", fn {x, k} -> "        #{x} = #{k}" end)}
      end
    end
  end
end
"""
Code.compile_string(src)
cap = 1_000_000_000_000   # 1000 ERG per period, past the 32-bit slack
period = 720
rule = apply(VestFull, :rule, [cap, period])
self_script = for i <- 1..8, do: 0x1000_0000 + i

ctx = fn h, next, v, pv, out0_script ->
  [h, next, v, v - pv, next + period, pv] ++ self_script ++ out0_script ++ ben
end

build = fn context, name ->
  pv = Enum.at(context, 5)
  d = cap - pv
  args = context ++ [div(d, 4294967296), rem(d, 4294967296), div(pv - 1, 4294967296), rem(pv - 1, 4294967296)]
  with {:ok, st, _} <- Pipeline.run(Pipeline.default(), %Statement{rels: [rule], args: args}),
       {:ok, claims} <- Lay.claims(Statement.lay(st), Enum.map(public, &String.to_atom/1)),
       w = Statement.witness(st),
       {:ok, spend} <- Spend.build(Statement.pred(st), w, claims: claims, len: Interpretation.len(w), name: name) do
    {:ok, uair} = Uair.emit(Statement.pred(st), w, claims, Interpretation.len(w))
    {:ok, spend, claims, uair}
  end
end

c1 = ctx.(1000, 900, 5_000_000_000_000, 250_000_000_000, self_script)
{:ok, sp1, claims, uair} = build.(c1, :vest1)
IO.inspect(Enum.map(claims, &elem(&1, 0)), label: "claim order")
IO.inspect({sp1.num_vars, sp1.num_cols, uair.num_public, length(uair.program), length(uair.word_lookups)},
  label: "num_vars, cols, num_public, program ops, word lookups")
deflated = fn bin -> z = :zlib.open(); :zlib.deflateInit(z, 9, :deflated, -15, 9, :default); o = IO.iodata_to_binary(:zlib.deflate(z, bin, :finish)); :zlib.close(z); byte_size(o) end
IO.inspect({byte_size(sp1.statement), byte_size(sp1.proof), deflated.(sp1.proof), sp1.prove_ms, sp1.verify_ms, sp1.backend},
  label: "statement bytes, proof bytes, proof deflated, prove_ms, verify_ms, backend")
File.write!(Path.join(out, "vest1.stmt"), sp1.statement)
File.write!(Path.join(out, "vest1.proof"), sp1.proof)
File.write!(Path.join(out, "vest1.ctx"), Enum.join(Enum.map(uair.columns |> Enum.take(uair.num_public), &hd/1), "\n"))

# A second, different spend of the same rule: later height, different amounts.
c2 = ctx.(1800, 1620, 4_750_000_000_000, 1_000_000_000_000, self_script)
{:ok, sp2, _, uair2} = build.(c2, :vest2)
cells = fn u -> u.num_public * 8 * Bitwise.bsl(1, Uair.num_vars(u)) end
p1 = binary_part(sp1.statement, 0, byte_size(sp1.statement) - cells.(uair))
p2 = binary_part(sp2.statement, 0, byte_size(sp2.statement) - cells.(uair2))
IO.inspect({byte_size(p1), p1 == p2, sp1.commitment == sp2.commitment}, label: "rule bytes, rule bytes equal across spends, whole-statement digests equal")
File.write!(Path.join(out, "vest2.stmt"), sp2.statement)
File.write!(Path.join(out, "vest2.proof"), sp2.proof)
File.write!(Path.join(out, "vest2.ctx"), Enum.join(Enum.map(uair2.columns |> Enum.take(uair2.num_public), &hd/1), "\n"))

# Spends the rule must refuse: each is asked of the compiler, which has to fail to derive.
bad = [
  {"too early (h < next)", ctx.(899, 900, 5_000_000_000_000, 250_000_000_000, self_script)},
  {"pays more than the cap", ctx.(1000, 900, 5_000_000_000_000, 1_000_000_000_001, self_script)},
  {"remainder under another rule", ctx.(1000, 900, 5_000_000_000_000, 250_000_000_000, Enum.map(self_script, &(&1 + 1)))},
  {"remainder short (value leaks)", List.replace_at(ctx.(1000, 900, 5_000_000_000_000, 250_000_000_000, self_script), 3, 4_000_000_000_000)},
  {"state not advanced", List.replace_at(ctx.(1000, 900, 5_000_000_000_000, 250_000_000_000, self_script), 4, 900)}
]
for {why, context} <- bad do
  r = try do
    case build.(context, :bad) do
      {:ok, _, _, _} -> "PROVED (bad!)"
      {:error, {reason, _}} -> "refused: #{reason}"
      other -> "refused: #{inspect(other) |> String.slice(0, 80)}"
    end
  rescue e -> "raised: #{Exception.message(e) |> String.slice(0, 80)}"
  end
  IO.puts("  #{why} -> #{r}")
end
