alias Zkfol.{Statement, Pipeline, Lay, Uair, Interpretation, Spend, Prover}
out = System.fetch_env!("OUT")
l = fn pre -> for i <- 1..8, do: "#{pre}#{i}" end
ben = for i <- 1..8, do: 0x9000_0000 + i * 7919
public = ~w(h v nx) ++ l.("s") ++ l.("i") ++ ~w(av anx) ++ l.("a") ++ l.("t") ++ ~w(bv) ++ l.("b") ++ l.("u")
params = public ++ ~w(hi lo ph pl)
eqs = fn xs, ys -> Enum.map_join(Enum.zip(xs, ys), "\n", fn {x, y} -> "        #{x} = #{y}" end) end
src = """
defmodule Vest3 do
  use Zkfol.Lang
  def rule(cap, period) do
    rel :vest do
      vest(#{Enum.join(params, ", ")}) do
        h >= nx
        v = av + bv
        bv = 1 + ph * 4294967296 + pl
        ph >= 0
        pl >= 0
        pl < 4294967296
        ^cap = bv + hi * 4294967296 + lo
        hi >= 0
        lo >= 0
        lo < 4294967296
        anx = nx + ^period
#{eqs.(l.("a"), l.("s"))}
#{eqs.(l.("b"), ben)}
#{eqs.(l.("u"), l.("i"))}
      end

      vest(#{Enum.join(params, ", ")}) do
        h >= nx
        ^cap = v + hi * 4294967296 + lo
        hi >= 0
        lo >= 0
        lo < 4294967296
        av = v
#{eqs.(l.("a"), ben)}
#{eqs.(l.("t"), l.("i"))}
      end
    end
  end
end
"""
File.write!(Path.join(out, "vest3_rule.ex.txt"), src)
Code.compile_string(src)
cap = 1_000_000_000_000
period = 720
rule = apply(Vest3, :rule, [cap, period])
script = for i <- 1..8, do: 0x1000_0000 + i
id = fn n -> for i <- 1..8, do: 0x2000_0000 + n * 100 + i end
zero8 = List.duplicate(0, 8)
two32 = 4294967296
continue = fn h, v, nx, pay, box ->
  ctx = [h, v, nx] ++ script ++ id.(box) ++ [v - pay, nx + period] ++ script ++ zero8 ++ [pay] ++ ben ++ id.(box)
  d = cap - pay
  {ctx, [div(d, two32), rem(d, two32), div(pay - 1, two32), rem(pay - 1, two32)]}
end
close = fn h, v, nx, box ->
  ctx = [h, v, nx] ++ script ++ id.(box) ++ [v, 0] ++ ben ++ id.(box) ++ [0] ++ zero8 ++ zero8
  d = cap - v
  {ctx, [div(d, two32), rem(d, two32), 0, 0]}
end
defl = fn bin -> z = :zlib.open(); :zlib.deflateInit(z, 9, :deflated, -15, 9, :default); o = IO.iodata_to_binary(:zlib.deflate(z, bin, :finish)); :zlib.close(z); byte_size(o) end
build = fn {ctx, priv}, name ->
  with {:ok, st, _} <- Pipeline.run(Pipeline.default(), %Statement{rels: [rule], args: ctx ++ priv}),
       {:ok, claims} <- Lay.claims(Statement.lay(st), Enum.map(public, &String.to_atom/1)),
       w = Statement.witness(st),
       {:ok, uair} <- Uair.emit(Statement.pred(st), w, claims, Interpretation.len(w)),
       {:ok, sp} <- Spend.build(Statement.pred(st), w, claims: claims, len: Interpretation.len(w), name: name) do
    File.write!(Path.join(out, "#{name}.stmt"), sp.statement)
    File.write!(Path.join(out, "#{name}.proof"), sp.proof)
    File.write!(Path.join(out, "#{name}.ctx"), Enum.join(Enum.map(Enum.take(uair.columns, uair.num_public), &hd/1), "\n"))
    File.write!(Path.join(out, "#{name}.names"), Enum.join(Enum.map(claims, &elem(&1, 0)), "\n"))
    rule_bytes = binary_part(sp.statement, 0, byte_size(sp.statement) - uair.num_public * 8 * Bitwise.bsl(1, sp.num_vars))
    IO.inspect({name, Interpretation.len(w), sp.num_vars, sp.num_cols, uair.num_public, length(uair.program), length(uair.word_lookups),
      byte_size(rule_bytes), byte_size(sp.proof), defl.(sp.proof), Float.round(sp.prove_ms, 1), Float.round(sp.verify_ms, 1)},
      label: "name, len, num_vars, cols, public, ops, lookups, rule bytes, proof, deflated, prove_ms, verify_ms")
    {:ok, rule_bytes, uair, claims}
  end
end
{:ok, ra, ua, claims} = build.(continue.(1000, 5_000_000_000_000, 900, 250_000_000_000, 1), :v3a)
{:ok, rb, _, _} = build.(continue.(1800, 4_750_000_000_000, 1620, 1_000_000_000_000, 2), :v3b)
{:ok, rc, uc, _} = build.(close.(9000, 600_000_000_000, 2340, 3), :v3c)
IO.inspect({ra == rb, ra == rc, Base.encode16(:crypto.hash(:sha256, ra), case: :lower) |> String.slice(0, 16)}, label: "rule bytes equal: two continue spends / continue vs close / sha256")
IO.inspect(Enum.map(claims, &elem(&1, 0)) |> Enum.take(4), label: "first claims")
IO.inspect(build.(continue.(1000, 5_000_000_000_000, 900, 1_000_000_000_001, 1), :bad1) |> elem(0), label: "over cap")
IO.inspect(build.(close.(9000, 1_600_000_000_000, 2340, 3), :bad2) |> elem(0), label: "close while more than cap remains")

sweep = fn label, uair ->
  names = File.read!(Path.join(out, "#{label}.names")) |> String.split("\n")
  results =
    for {name, col} <- Enum.with_index(names), delta <- [1, -1], hd(Enum.at(uair.columns, col)) + delta >= 0 do
      forged = %{uair | columns: List.update_at(uair.columns, col, fn cells -> Enum.map(cells, &(&1 + delta)) end)}
      case Prover.prove_uair(forged, name: :forged, timeout: :infinity) do
        {:ok, _, _} -> {:proved, name, delta}
        {:error, _} -> :rejected
      end
    end
  proved = Enum.filter(results, &is_tuple/1)
  IO.puts("#{label}: #{length(results)} single-fact forgeries, #{length(results) - length(proved)} rejected, proved: #{inspect(proved)}")
end
sweep.("v3a", ua)
sweep.("v3c", uc)
