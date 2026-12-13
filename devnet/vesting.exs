# The compiler's half of a vesting box on the devnet: what locks one, and what opens one.
#
# Run from a zkFOL checkout that has Zkfol.Contract (branch claude/contract-spend on
# zkFOL 0.5.0, claude/public-line on 0.7.0), after `mix deps.get` and
# `MIX_ENV=test mix compile`:
#
#   CAP=<nanoERG> FLOOR=<nanoERG> PERIOD=<blocks> PAYEE=<64 hex> OUT=<dir> \
#     [FACTS=<55 numbers, comma separated>] MIX_ENV=test mix run <node>/devnet/vesting.exs
#
# PAYEE is the Blake2b256 of the beneficiary's script as the node writes it, which
# `ModulusTx scripthash <address>` prints. The rule is docs/contracts-design.md section
# 8, the one `Examples.EContract.vesting/4` builds.
#
# Without FACTS this writes what a box is locked with: rule.hex, descriptor.hex and
# commitment.hex. None of them depends on a spend, so they are emitted from a context
# made up here for the purpose.
#
# With FACTS it writes those and the proof of this one spend, twice: proof.hex under raw
# DEFLATE, which is what the input of a version 4 box carries, and proof.raw.hex as the
# prover wrote it, which is what travels beside a transaction that spends a version 5
# box. FACTS are the node's own numbers for the transaction, presence first, as
# `ModulusTx vest ... facts` prints them. If the rule does not hold at them there is no
# proof to write: the reason is printed and the exit code is 1.
alias Examples.EContract
alias Zkfol.{Contract, Pipeline, Refusal, Statement}

number = &String.to_integer(System.fetch_env!(&1))
[cap, floor, period] = Enum.map(~w(CAP FLOOR PERIOD), number)
payee = for <<word::32 <- Base.decode16!(System.fetch_env!("PAYEE"), case: :mixed)>>, do: word
out = System.fetch_env!("OUT")
8 = length(payee)

# A box of exactly cap + floor, continuing: the least a continuing spend can be.
made_up = fn ->
  script = List.duplicate(1, 8)
  box = List.duplicate(2, 8)

  [1, cap + floor, 1] ++
    script ++
    box ++ [floor, 1 + period] ++ script ++ List.duplicate(0, 8) ++ [cap] ++ payee ++ box
end

{context, spending?} =
  case System.get_env("FACTS") do
    nil ->
      {made_up.(), false}

    facts ->
      [1 | context] = facts |> String.split(",") |> Enum.map(&String.to_integer/1)
      {context, true}
  end

deflated = fn proof ->
  z = :zlib.open()
  :ok = :zlib.deflateInit(z, :best_compression, :deflated, -15, 9, :default)
  bytes = IO.iodata_to_binary(:zlib.deflate(z, proof, :finish))
  :zlib.close(z)
  bytes
end

written = fn name, bytes ->
  File.write!(Path.join(out, name), Base.encode16(bytes, case: :lower))
end

refused = fn refusal ->
  IO.puts(:stderr, "no spend: " <> Refusal.message(refusal))
  System.halt(1)
end

solved =
  Pipeline.run(Pipeline.default(), %Statement{
    rels: [EContract.vesting(cap, floor, period, payee)],
    args: context
  })

with {:ok, statement, _trace} <- solved,
     {:ok, contract} <- Contract.build(statement, EContract.bindings()) do
  File.mkdir_p!(out)
  written.("rule.hex", contract.rule)
  written.("descriptor.hex", contract.descriptor)
  written.("commitment.hex", contract.commitment)

  if spending? do
    written.("proof.hex", deflated.(contract.proof))
    written.("proof.raw.hex", contract.proof)
  end

  IO.puts(
    "commitment #{Base.encode16(contract.commitment, case: :lower)} " <>
      "rule #{byte_size(contract.rule)} B descriptor #{byte_size(contract.descriptor)} B" <>
      if(spending?,
        do:
          " proof #{byte_size(contract.proof)} B raw, #{byte_size(deflated.(contract.proof))} B deflated, " <>
            "proved in #{Float.round(contract.prove_ms, 1)} ms",
        else: ""
      )
  )
else
  {:error, _pass, refusal, _trace} -> refused.(refusal)
  {:error, refusal} -> refused.(refusal)
end
