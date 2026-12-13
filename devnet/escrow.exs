# The compiler's half of an escrow on the devnet: what locks one, and what settles one.
#
# Run from a zkFOL checkout that has the escrow (branch claude/contract-escrow on zkFOL
# 0.5.0, claude/public-line on 0.7.0), after `mix deps.get` and
# `MIX_ENV=test mix compile`:
#
#   OUT=<dir> [FACTS=<48 numbers, comma separated>] \
#     MIX_ENV=test mix run <node>/devnet/escrow.exs
#
# The rule is docs/contracts-design.md section 16, the one `Examples.EContract.escrow/0`
# builds. It takes no parameter. Who the buyer, the seller and the arbiter are, and the
# timeout, are in a box's registers, so every escrow is locked by the one commitment
# this writes.
#
# Without FACTS this writes what a box is locked with: rule.hex, descriptor.hex and
# commitment.hex, from a context made up here.
#
# With FACTS it writes those and proof.raw.hex, the proof as the prover wrote it. A
# spend carries its three signature slots in front of that, which `ModulusTx own ... tx`
# puts there. FACTS are the node's own numbers for the transaction, presence first, as
# `ModulusTx own ... facts` prints them. If the rule does not hold at them there is no
# proof to write: the reason is printed and the exit code is 1.
alias Examples.EContract
alias Zkfol.{Contract, Pipeline, Refusal, Statement}

out = System.fetch_env!("OUT")

# A release the buyer signed, of a box of one nanoERG: who signed, the height and the
# timeout, the value in and out, then five digests, the payee's being the seller's.
made_up = fn ->
  [buyer, seller, box] = for n <- 1..3, do: List.duplicate(n, 8)
  [1, 0, 0, 1, 1, 1, 1] ++ buyer ++ seller ++ box ++ seller ++ box
end

{context, spending?} =
  case System.get_env("FACTS") do
    nil ->
      {made_up.(), false}

    facts ->
      [1 | context] = facts |> String.split(",") |> Enum.map(&String.to_integer/1)
      {context, true}
  end

written = fn name, bytes ->
  File.write!(Path.join(out, name), Base.encode16(bytes, case: :lower))
end

refused = fn refusal ->
  IO.puts(:stderr, "no spend: " <> Refusal.message(refusal))
  System.halt(1)
end

solved = Pipeline.run(Pipeline.default(), %Statement{rels: [EContract.escrow()], args: context})

with {:ok, statement, _trace} <- solved,
     {:ok, contract} <- Contract.build(statement, EContract.escrow_bindings()) do
  File.mkdir_p!(out)
  written.("rule.hex", contract.rule)
  written.("descriptor.hex", contract.descriptor)
  written.("commitment.hex", contract.commitment)
  if spending?, do: written.("proof.raw.hex", contract.proof)

  IO.puts(
    "commitment #{Base.encode16(contract.commitment, case: :lower)} " <>
      "rule #{byte_size(contract.rule)} B descriptor #{byte_size(contract.descriptor)} B" <>
      if(spending?,
        do:
          " proof #{byte_size(contract.proof)} B, proved in #{Float.round(contract.prove_ms, 1)} ms",
        else: ""
      )
  )
else
  {:error, _pass, refusal, _trace} -> refused.(refusal)
  {:error, refusal} -> refused.(refusal)
end
